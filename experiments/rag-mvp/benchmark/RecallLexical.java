import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.apache.lucene.analysis.cn.smart.SmartChineseAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.FSDirectory;
import org.postgresql.PGConnection;

class RecallLexical {
    record Tokens(List<String> terms, List<Integer> positions) {}
    record Case(String group, int expected, String question) {}

    static final String SQL = """
        SELECT id FROM chunks WHERE lexemes @@ ?::tsquery
        ORDER BY ts_rank_cd(lexemes, ?::tsquery) DESC, id LIMIT 8
        """;
    static final FieldType PRETOKENIZED = new FieldType(TextField.TYPE_NOT_STORED);
    static final Sort ORDER = new Sort(SortField.FIELD_SCORE, new SortField("id_sort", SortField.Type.INT));

    static Tokens tokens(SmartChineseAnalyzer analyzer, String text) throws IOException {
        List<String> terms = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        try (var stream = analyzer.tokenStream("body", text)) {
            var term = stream.addAttribute(CharTermAttribute.class);
            var increment = stream.addAttribute(PositionIncrementAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                terms.add(term.toString());
                positions.add(increment.getPositionIncrement());
            }
            stream.end();
        }
        return new Tokens(terms, positions);
    }

    static String vector(Tokens tokens) {
        var result = new StringJoiner(" ");
        int position = 0;
        for (int i = 0; i < tokens.terms().size(); i++) {
            position += tokens.positions().get(i);
            result.add(quote(tokens.terms().get(i)) + ":" + position);
        }
        return result.toString();
    }

    static String quote(String term) {
        return "'" + term.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    static void buildPostgres(Connection connection, Path tokenFile) throws Exception {
        long start = System.nanoTime();
        try (var statement = connection.createStatement();
             var input = Files.newBufferedReader(tokenFile)) {
            statement.execute("CREATE TABLE chunks(id int NOT NULL, lexemes tsvector NOT NULL)");
            long rows = connection.unwrap(PGConnection.class).getCopyAPI()
                .copyIn("COPY chunks FROM STDIN", input);
            if (rows != 256000) throw new IllegalStateException("Unexpected row count " + rows);
            double copy = ms(start);
            start = System.nanoTime();
            statement.execute("CREATE INDEX chunks_gin ON chunks USING gin(lexemes)");
            statement.execute("ANALYZE chunks");
            System.out.printf("PG load %.1f ms, GIN + analyze %.1f ms%n", copy, ms(start));
            try (var result = statement.executeQuery("""
                SELECT version(), pg_relation_size('chunks_gin'), pg_total_relation_size('chunks')
                """)) {
                result.next();
                System.out.printf("%s | GIN bytes %d | total bytes %d%n",
                    result.getString(1), result.getLong(2), result.getLong(3));
            }
        }
    }

    static void buildLucene(FSDirectory directory, Path tokenFile,
                            SmartChineseAnalyzer analyzer) throws Exception {
        long start = System.nanoTime();
        try (var index = new IndexWriter(directory, new IndexWriterConfig(analyzer));
             var input = Files.newBufferedReader(tokenFile)) {
            String line;
            while ((line = input.readLine()) != null) {
                var fields = line.split("\t", 2);
                int key = Integer.parseInt(fields[0]);
                var doc = new Document();
                // Decode the exact same lexemes and positions already sent to PostgreSQL.
                var stream = new org.apache.lucene.analysis.TokenStream() {
                    final String[] entries = fields[1].split(" ");
                    final CharTermAttribute term = addAttribute(CharTermAttribute.class);
                    final PositionIncrementAttribute increment = addAttribute(PositionIncrementAttribute.class);
                    int cursor, previous;
                    @Override public void reset() throws IOException {
                        super.reset();
                        cursor = previous = 0;
                    }
                    @Override public boolean incrementToken() {
                        if (cursor == entries.length) return false;
                        clearAttributes();
                        String entry = entries[cursor++];
                        int end = entry.lastIndexOf(':');
                        int position = Integer.parseInt(entry.substring(end + 1));
                        term.append(entry.substring(1, end - 1).replace("''", "'").replace("\\\\", "\\"));
                        increment.setPositionIncrement(position - previous);
                        previous = position;
                        return true;
                    }
                };
                doc.add(new Field("body", stream, PRETOKENIZED));
                doc.add(new NumericDocValuesField("id_sort", key));
                index.addDocument(doc);
            }
        }
        long bytes = 0;
        for (String file : directory.listAll()) bytes += directory.fileLength(file);
        System.out.printf("Lucene load + index %.1f ms | bytes %d%n", ms(start), bytes);
    }

    static List<Integer> postgres(PreparedStatement statement, Set<String> terms) throws SQLException {
        String query = String.join(" | ", terms.stream().map(RecallLexical::quote).toList());
        statement.setString(1, query);
        statement.setString(2, query);
        var hits = new ArrayList<Integer>();
        try (var result = statement.executeQuery()) {
            while (result.next()) hits.add(result.getInt(1));
        }
        return hits;
    }

    static List<Integer> lucene(IndexSearcher searcher, Set<String> terms) throws IOException {
        var query = new BooleanQuery.Builder();
        for (String term : terms) query.add(new TermQuery(new Term("body", term)), BooleanClause.Occur.SHOULD);
        var hits = searcher.search(query.build(), 8, ORDER);
        return Arrays.stream(hits.scoreDocs).map(hit -> (Integer) ((FieldDoc) hit).fields[1]).toList();
    }

    static double ms(long start) { return (System.nanoTime() - start) / 1e6; }

    static Set<String> queryTerms(SmartChineseAnalyzer analyzer, String question,
                                  Set<String> common) throws IOException {
        var terms = new LinkedHashSet<>(tokens(analyzer, question).terms());
        var filtered = new LinkedHashSet<>(terms);
        filtered.removeAll(common);
        return filtered.isEmpty() ? terms : filtered;
    }

    static void measure(String engine, Case sample, SmartChineseAnalyzer analyzer,
                        PreparedStatement statement, IndexSearcher searcher, PrintWriter output,
                        int round, Set<String> common) throws Exception {
        long start = System.nanoTime();
        var terms = queryTerms(analyzer, sample.question(), common);
        var hits = engine.equals("pg") ? postgres(statement, terms) : lucene(searcher, terms);
        double elapsed = ms(start);
        if (round >= 0) {
            output.printf(Locale.ROOT, "%d\t%s\t%s\t%.6f\t%d\t%s\t%s%n", round, engine,
                sample.group(), elapsed, hits.indexOf(sample.expected()) + 1, sample.question(), hits);
        }
    }

    static void explain(Connection connection, String name, String question,
                        SmartChineseAnalyzer analyzer, Set<String> common) throws Exception {
        try (var statement = connection.prepareStatement("EXPLAIN (ANALYZE, BUFFERS) " + SQL)) {
            String query = String.join(" | ", queryTerms(analyzer, question, common).stream().map(RecallLexical::quote).toList());
            statement.setString(1, query);
            statement.setString(2, query);
            System.out.println(name + " " + query);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) System.out.println(rows.getString(1));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        var samples = Files.readAllLines(root.resolve("queries.tsv")).stream().map(line -> {
            String[] fields = line.split("\t", 3);
            return new Case(fields[0], Integer.parseInt(fields[1]), fields[2]);
        }).toList();
        try (var analyzer = new SmartChineseAnalyzer();
             var directory = FSDirectory.open(root.resolve("lucene"));
             var conn = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" + args[1] + "/postgres?prepareThreshold=0",
                 System.getProperty("user.name"), System.getenv("LEXICAL_BENCHMARK_DB_PASSWORD"));
             var output = new PrintWriter(Files.newBufferedWriter(Path.of(args[2])))) {
            Path tokenFile = root.resolve("tokens.tsv");
            boolean dropCommon = args[3].equals("drop-common");
            Map<String, Integer> documentFrequency = new HashMap<>();
            long start = System.nanoTime();
            try (var chunks = Files.newBufferedReader(root.resolve("chunks.tsv"));
                 var out = Files.newBufferedWriter(tokenFile)) {
                String line;
                while ((line = chunks.readLine()) != null) {
                    var fields = line.split("\t", 2);
                    var analyzed = tokens(analyzer, fields[1]);
                    if (dropCommon) {
                        for (String term : new HashSet<>(analyzed.terms())) {
                            documentFrequency.merge(term, 1, Integer::sum);
                        }
                    }
                    out.write(fields[0] + "\t" + vector(analyzed) + "\n");
                }
            }
            System.out.printf("Shared tokenization + spool %.1f ms%n", ms(start));
            var common = new TreeSet<String>();
            documentFrequency.forEach((term, count) -> {
                if (count >= 128000) common.add(term);
            });
            System.out.println("Excluded common terms " + common);
            buildPostgres(conn, tokenFile);
            buildLucene(directory, tokenFile, analyzer);
            try (var reader = DirectoryReader.open(directory); var statement = conn.prepareStatement(SQL)) {
                if (reader.numDocs() != 256000) throw new IllegalStateException("Unexpected Lucene document count");
                var searcher = new IndexSearcher(reader);
                searcher.setSimilarity(new BM25Similarity());
                explain(conn, "ID plan", samples.stream().filter(c -> c.group().equals("id")).findFirst().orElseThrow().question(), analyzer, common);
                explain(conn, "Broad plan", samples.stream().filter(c -> c.group().equals("broad")).findFirst().orElseThrow().question(), analyzer, common);
                output.println("round\tengine\tgroup\tms\tevidence_rank\tquestion\thits");
                for (int round = -1; round < 5; round++) {
                    var order = new ArrayList<>(samples);
                    Collections.shuffle(order, new Random(20261203L + round));
                    int index = 0;
                    for (var sample : order) {
                        if (round >= 0 && sample.group().equals("warmup")) continue;
                        String first = (round + index++) % 2 == 0 ? "pg" : "lucene";
                        measure(first, sample, analyzer, statement, searcher, output, round, common);
                        measure(first.equals("pg") ? "lucene" : "pg", sample, analyzer, statement, searcher, output, round, common);
                    }
                    output.flush();
                    if (output.checkError()) throw new IOException("Failed to write results");
                    System.out.println("Completed round " + round);
                }
            }
        }
    }
}
