package edu.project2.rag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.lucene.analysis.cjk.CJKAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.SearcherFactory;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.springframework.ai.document.Document;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
final class LexicalIndex implements AutoCloseable {
    private final ByteBuffersDirectory directory = new ByteBuffersDirectory();
    private final CJKAnalyzer analyzer = new CJKAnalyzer();
    private final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer));
    private final SearcherManager searchers = new SearcherManager(writer, new SearcherFactory());

    LexicalIndex() throws IOException {}

    void publish(JdbcClient jdbc, String generation, UUID version) {
        try {
            jdbc.sql("""
                    SELECT chunk_id, source_title, section_title, body
                    FROM rag_mvp_chunks
                    WHERE generation = :generation
                      AND (CAST(:version AS text) IS NULL OR starts_with(chunk_id, CAST(:version AS text) || ':'))
                    """).param("generation", generation).param("version", version).query(rs -> {
                while (rs.next()) {
                    String id = rs.getString("chunk_id");
                    String key = generation + "/" + id;
                    String scope = id.contains(":") ? generation + "/" + id.substring(0, id.indexOf(':')) : generation;
                    var doc = new org.apache.lucene.document.Document();
                    doc.add(new StringField("key", key, Field.Store.NO));
                    doc.add(new StringField("scope", scope, Field.Store.NO));
                    doc.add(new StringField("id", id, Field.Store.YES));
                    doc.add(new TextField("title", rs.getString("source_title"), Field.Store.YES));
                    doc.add(new TextField("section", rs.getString("section_title"), Field.Store.YES));
                    doc.add(new TextField("body", rs.getString("body"), Field.Store.YES));
                    try {
                        writer.updateDocument(new Term("key", key), doc);
                    }
                    catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                return true;
            });
            searchers.maybeRefreshBlocking();
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<Document> find(String text, String corpus, String uploads, List<String> versions, int limit) {
        var scopes = new ArrayList<BytesRef>();
        scopes.add(new BytesRef(corpus));
        versions.forEach(id -> scopes.add(new BytesRef(uploads + "/" + id)));
        try {
            var query = new BooleanQuery.Builder()
                    .add(new TermInSetQuery("scope", scopes), BooleanClause.Occur.FILTER)
                    .add(match(text), BooleanClause.Occur.MUST).build();
            IndexSearcher searcher = searchers.acquire();
            try {
                var stored = searcher.storedFields();
                var result = new ArrayList<Document>();
                for (var hit : searcher.search(query, limit).scoreDocs) {
                    var row = stored.document(hit.doc);
                    result.add(Document.builder().id(row.get("id")).text(row.get("body"))
                            .metadata(Map.of("title", row.get("title"), "section", row.get("section")))
                            .score((double) hit.score).build());
                }
                return result;
            }
            finally {
                searchers.release(searcher);
            }
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Query match(String text) throws IOException {
        var tokens = new java.util.LinkedHashSet<String>();
        try (var stream = analyzer.tokenStream("body", text)) {
            var term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                tokens.add(term.toString());
            }
            stream.end();
        }
        if (tokens.isEmpty()) {
            return new MatchNoDocsQuery();
        }
        var fields = new ArrayList<Query>();
        for (String field : List.of("title", "section", "body")) {
            var terms = new BooleanQuery.Builder();
            for (String token : tokens) {
                terms.add(new TermQuery(new Term(field, token)), BooleanClause.Occur.SHOULD);
            }
            fields.add(new BoostQuery(terms.build(), field.equals("title") ? 2f : 1f));
        }
        return new org.apache.lucene.search.DisjunctionMaxQuery(fields, 0f);
    }

    @Override
    public void close() throws IOException {
        searchers.close();
        writer.close();
        analyzer.close();
        directory.close();
    }
}
