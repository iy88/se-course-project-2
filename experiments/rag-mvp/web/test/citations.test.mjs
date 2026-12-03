import assert from 'node:assert/strict';
import test from 'node:test';
import { citationText, filesForCitations, remarkCitations, thinkingText } from '../src/citations.js';

const references = new Map([
  ['S1', { reference: 'S1', fileKey: 'pdf-version', fileName: 'lab.pdf' }],
  ['S2', { reference: 'S2', fileKey: 'word-version', fileName: 'notes.docx' }],
  ['S3', { reference: 'S3', fileKey: 'pdf-version', fileName: 'lab.pdf' }],
  ['S4', { reference: 'S4', fileKey: 'another-file', fileName: 'extra.pdf' }],
]);

const marker = id => `⟦${id}:9a34ff2cba28bb1b⟧`;
const markers = new Map([...references.keys()].map(id => [marker(id), id]));

test('distinguishes exact citations from literal brackets, other turns and code', () => {
  const literal = '字面 [S1]、[s1]、［S3，S1］、⟦S1:0000000000000000⟧';
  const tree = { type: 'root', children: [{ type: 'paragraph', children: [
    { type: 'strong', children: [{ type: 'text', value: `有据可查${marker('S3')}${marker('S1')}` }] },
    { type: 'text', value: ` 另见 ${marker('S2')}${marker('S1')} ${literal}` },
    { type: 'inlineCode', value: '[S4]' },
    { type: 'link', url: '#sample', children: [{ type: 'text', value: marker('S4') }] },
  ] }] };
  remarkCitations({ markers })(tree);
  assert.deepEqual(tree.children[0].children[0].children.map(node => node.data?.hProperties['data-citation-id'] ?? node.value),
    ['有据可查', 'S3', 'S1']);
  assert.equal(tree.children[0].children.at(-3).value, ` ${literal}`);
  assert.equal(tree.children[0].children.at(-2).value, '[S4]');
  assert.equal(tree.children[0].children.at(-1).children[0].value, marker('S4'));
  assert.equal(tree.children.at(-1).data.hProperties['data-citation-ids'], 'S3 S1 S2');
});

test('hides a split citation marker until a streaming delta completes it', () => {
  const prefix = '正文 [S1] ';
  const partial = prefix + marker('S1').slice(0, -2);
  assert.equal(citationText(partial, markers, true), prefix);
  assert.equal(citationText(prefix + marker('S1'), markers, true), prefix + marker('S1'));
  assert.equal(citationText(prefix + '⟦字面', markers, true), prefix + '⟦字面');
  assert.equal(citationText(partial, markers, false), partial);
});

test('shows a readable plain label when thinking mentions a current marker', () => {
  assert.equal(thinkingText(`在查 [s1] 和 ${marker('S1')}`, markers, false), '在查 [s1] 和 [S1]');
});

test('groups cited excerpts by file identity, preserving order and ignoring duplicates', () => {
  const groups = filesForCitations(['S3', 'S2', 'S1', 'S3', 'S9'], references);
  assert.deepEqual([...groups.keys()], ['pdf-version', 'word-version']);
  assert.deepEqual(groups.get('pdf-version').citations.map(source => source.reference), ['S3', 'S1']);
  assert.deepEqual(groups.get('word-version').citations.map(source => source.reference), ['S2']);
});
