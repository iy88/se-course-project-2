import { CloseOutlined, FileTextOutlined } from '@ant-design/icons';
import { Popover } from 'antd';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { citationMarkers, citationText, filesForCitations, remarkCitations, thinkingText } from './citations';
import { Picture } from './source-picture';

const emptyCitations = [];
const hiddenElements = ['img'];

function CitationPreview({ sources, fileTag }) {
  const { fileName } = sources[0];
  const panelId = useId();
  const trigger = useRef(null);
  const panel = useRef(null);
  const [hovered, setHovered] = useState(false);
  const [pinned, setPinned] = useState(false);
  const open = hovered || pinned;

  function close() {
    setHovered(false);
    setPinned(false);
  }

  useEffect(() => {
    if (!open) return;
    function onKey(event) {
      if (event.key !== 'Escape') return;
      if (panel.current?.contains(document.activeElement)) trigger.current?.focus();
      setHovered(false);
      setPinned(false);
    }
    function onPointer(event) {
      if (!trigger.current?.contains(event.target) && !panel.current?.contains(event.target)) {
        setHovered(false);
        setPinned(false);
      }
    }
    document.addEventListener('keydown', onKey);
    document.addEventListener('pointerdown', onPointer);
    return () => {
      document.removeEventListener('keydown', onKey);
      document.removeEventListener('pointerdown', onPointer);
    };
  }, [open]);

  const preview = (
    <div id={panelId} className="citation-preview" ref={panel} tabIndex={-1} role="region" aria-label={fileName + '引用预览'}>
      <header><FileTextOutlined /><strong>{fileName}</strong>
        <button type="button" className="citation-dismiss" aria-label="关闭引用预览" onClick={() => {
          trigger.current?.focus();
          close();
        }}><CloseOutlined /></button>
      </header>
      <div className="citation-excerpts">
        {sources.map(source => (
          <section key={source.reference}>
            <h3><span className="reference">{source.reference}</span> {source.location}</h3>
            {source.title !== fileName && <p className="citation-title">{source.title}</p>}
            <p className="citation-excerpt">{source.excerpt}</p>
            {Boolean(source.images?.length) && <div className="source-gallery">
              {source.images.map(image => <Picture key={image.id} image={image} />)}
            </div>}
          </section>
        ))}
      </div>
    </div>
  );

  return (
    <Popover content={preview} placement="topLeft" trigger={['hover', 'focus']}
      open={open} onOpenChange={setHovered} mouseEnterDelay={0.2} mouseLeaveDelay={0.15}
      classNames={{ root: 'citation-overlay' }} destroyOnHidden>
      <button ref={trigger} type="button" className={fileTag ? 'citation-file-tag' : 'citation-token'}
        aria-label={fileTag ? `查看文件 ${fileName} 的引用` : `查看引用 ${sources[0].reference}`}
        aria-expanded={open} aria-controls={open ? panelId : undefined}
        onClick={event => {
          if (pinned) {
            close();
            return;
          }
          setPinned(true);
          if (event.detail === 0) requestAnimationFrame(() => panel.current?.focus());
        }}>
        {fileTag ? <><FileTextOutlined /><span>{fileName}</span>
          {sources.length > 1 && <small>{sources.length} 处</small>}</> : sources[0].reference}
      </button>
    </Popover>
  );
}

export function AnswerMarkdown({ text, citations = emptyCitations, streaming }) {
  const options = useMemo(() => {
    const references = new Map(citations.map(source => [source.reference, source]));
    const markers = citationMarkers(citations);
    return {
      markers,
      plugins: [remarkGfm, [remarkCitations, { markers }]],
      renderers: {
        'rag-citation': props => <CitationPreview sources={[references.get(props['data-citation-id'])]} />,
        'rag-citation-list': props => {
          const files = filesForCitations(props['data-citation-ids'].split(' '), references);
          return <section className="citation-footer" aria-label="引用文件">
            <h3>引用文件</h3>
            <div>{Array.from(files, ([fileKey, group]) =>
              <CitationPreview key={fileKey} sources={group.citations} fileTag />)}</div>
          </section>;
        },
      },
    };
  }, [citations]);

  return <div className="markdown">
    <ReactMarkdown skipHtml remarkPlugins={options.plugins} components={options.renderers}
      disallowedElements={hiddenElements}>{citationText(text, options.markers, streaming)}</ReactMarkdown>
  </div>;
}

export function ThinkingPanel({ text, active, citations = emptyCitations }) {
  const details = useRef(null);
  const markers = useMemo(() => citationMarkers(citations), [citations]);

  useEffect(() => { details.current.open = active; }, [active]);

  return <details className="thinking-panel" ref={details}>
    <summary><span>模型思考</span>{active && <small>正在输出</small>}</summary>
    <div className="thinking-content markdown">
      <ReactMarkdown skipHtml remarkPlugins={[remarkGfm]} disallowedElements={hiddenElements}>
        {thinkingText(text, markers, active)}
      </ReactMarkdown>
    </div>
  </details>;
}
