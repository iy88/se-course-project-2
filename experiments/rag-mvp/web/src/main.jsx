import { ArrowRightOutlined, BookOutlined, CaretRightOutlined, DatabaseOutlined, ExperimentOutlined,
  FileTextOutlined, SearchOutlined, SwapOutlined, UploadOutlined } from '@ant-design/icons';
import { Alert, Button, ConfigProvider, Input } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { AnswerMarkdown, ThinkingPanel } from './answer.jsx';
import { Picture } from './source-picture.jsx';
import { ask, useRun } from './stream';
import './style.css';

const examples = [
  ['实验迟交', '2026 年秋季的软件工程实验报告迟交多久还能补交？成绩上限是多少？请与旧版比较。'],
  ['研讨室预约', '图书馆研讨室可以提前几天预约？如果迟到，几分钟后会释放？'],
  ['GPU 机时', 'GPU 实验机的机时要提前多久预约？成果目录保留几天？'],
];
const stageLabels = {
  idle: '等待提问', recalling: '正在召回', reranking: '正在重排', generating: '正在接收模型输出',
  done: '生成完成', cancelled: '已停止接收', error: '运行失败',
};
const maxPrompt = 1200;
const isRunning = status => ['recalling', 'reranking', 'generating'].includes(status);
const number = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 3, maximumFractionDigits: 3 });

const uploadErrors = {
  400: '请选择一个非空文件。', 413: '文件超过 20 MiB。',
  422: '无法解析所选文件，请检查格式、文件完整性和加密状态。',
  502: '百炼向量化失败，请稍后重试。', 503: '索引正在初始化，请稍后重试。',
};

function DocumentUpload({ ready, onImported }) {
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const inFlight = useRef(false);

  async function submit(event) {
    event.preventDefault();
    if (inFlight.current) return;
    const form = event.currentTarget;
    const input = form.elements.namedItem('file');
    const file = input.files[0];
    if (!file || file.size === 0 || file.size > 20 * 1024 * 1024) {
      input.setCustomValidity(file?.size > 20 * 1024 * 1024 ? '文件超过 20 MiB。' : '请选择一个非空文件。');
      input.reportValidity();
      return;
    }
    const data = new FormData(form);
    inFlight.current = true;
    setBusy(true);
    setResult(null);
    setError('');
    try {
      const response = await fetch(form.action, { method: 'POST', body: data });
      if (!response.ok) throw new Error(uploadErrors[response.status] ?? '入库失败，请检查本机数据库和后端。');
      const imported = await response.json();
      setResult(imported);
      form.reset();
      onImported();
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : '入库失败。');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return (
    <section className="card documents-card" aria-labelledby="documents-title">
      <h2 id="documents-title"><UploadOutlined /> 资料入库</h2>
      <form action="/api/documents" method="post" encType="multipart/form-data"
        aria-labelledby="documents-title" onSubmit={submit}>
        <label htmlFor="document-file">选择文档或图片</label>
        <div className="upload-actions">
          <input id="document-file" name="file" type="file" required disabled={busy}
            accept=".pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.png,.jpg,.jpeg,.md,.txt"
            aria-describedby="upload-help" onChange={event => {
              event.target.setCustomValidity(''); setError(''); setResult(null);
            }} />
          <Button htmlType="submit" loading={busy} disabled={!ready || busy}>上传并索引</Button>
        </div>
        <p id="upload-help">支持 PDF、Office、PNG、JPEG、MD 和 TXT，单文件上限 20 MiB。同名文件更新为最新导入版本。</p>
        <div className="upload-status" role="status">
          {busy && '正在解析和生成向量…'}
          {result && <span><strong>{result.fileName}</strong> · {result.reused ? '已入库' : '入库完成'} · {result.chunks} 个切片 · {result.images} 处配图</span>}
        </div>
        {error && <Alert showIcon type="error" title={error} />}
        {Boolean(result?.warnings.length) && <Alert showIcon type="warning" title={result.warnings.join(' ')} />}
      </form>
    </section>
  );
}

function Results({ rankMode, hits, busy, limit, demo }) {
  const heading = rankMode ? '重排结果' : '召回结果';
  return (
    <section className="card result-card" aria-label={heading}>
      <div className="result-header">
        <div className={"icon-tile " + (rankMode ? 'green' : 'blue')}>
          {rankMode ? <SwapOutlined /> : <SearchOutlined />}
        </div>
        <div><h2>{heading}</h2><p>{rankMode ? (demo ? '本地相关性' : '百炼 Reranker 相关性') : 'Lucene BM25 + pgvector 混合召回得分'}</p></div>
        <span className="result-count">{hits?.length ?? '—'} 条</span>
      </div>
      {hits === null && (
        <div className="empty-result">
          <BookOutlined /><p>{busy ? '正在检索资料…' : '结果将在提交问题后出现'}</p>
        </div>
      )}
      {hits?.length === 0 && <p className="empty-result">没有找到可用资料。</p>}
      {Boolean(hits?.length) && (
        <ol className="results" tabIndex={hits.length > 3 ? 0 : undefined} aria-label={heading + '列表'}>
          {hits.map(item => {
            const hit = rankMode ? item.hit : item;
            const score = rankMode ? item.score : item.similarity;
            return (
              <li key={hit.id}>
                <details>
                  <summary>
                    <span className="rank">{String(item.rank).padStart(2, '0')}</span>
                    <span className="source-title"><strong>{hit.section}</strong><small>{hit.title}
                      {Boolean(hit.images?.length) && ` · ${hit.images.length} 处配图`}</small></span>
                    <span className="scores">
                      <span className="score">{number.format(score)}</span>
                      {item.reference && <small className="reference">{item.reference}</small>}
                    </span>
                    <CaretRightOutlined className="row-caret" aria-hidden="true" />
                  </summary>
                  <p className="excerpt">{hit.text}</p>
                  {Boolean(hit.images?.length) && <div className="source-gallery result-images">
                    {hit.images.map(image => <Picture key={image.id} image={image} />)}
                  </div>}
                  <small className="result-origin">{rankMode ? `召回时排名 #${hit.rank}` : hit.id}</small>
                </details>
              </li>
            );
          })}
        </ol>
      )}
      {rankMode && <div className="result-foot"><span className="reference">S1</span> 前 {limit} 条作为模型上下文</div>}
    </section>
  );
}

function App() {
  const [question, setQuestion] = useState('');
  const [config, setConfig] = useState(null);
  const [configError, setConfigError] = useState('');
  const [importRevision, setImportRevision] = useState(0);
  const active = useRef(null);
  const inputRef = useRef(null);
  const { status, recall, rerank, prompt, markdown, thinking, error } = useRun();
  const running = isRunning(status);
  const thinkingActive = status === 'generating' && Boolean(thinking) && !markdown;

  useEffect(() => {
    const check = new AbortController();
    let timer;
    async function loadConfig() {
      try {
        const response = await fetch('/api/config', { signal: check.signal, cache: 'no-store' });
        if (!response.ok) throw new Error();
        const next = await response.json();
        if (check.signal.aborted) return;
        setConfig(next);
        setConfigError('');
        if (next.chunks === 0) timer = setTimeout(loadConfig, 1000);
      } catch {
        if (!check.signal.aborted) setConfigError('无法连接 RAG 后端。');
      }
    }
    loadConfig();
    return () => {
      check.abort();
      clearTimeout(timer);
    };
  }, [importRevision]);

  useEffect(() => () => active.current?.abort(), []);

  async function submit(event) {
    event.preventDefault();
    const text = question.trim();
    if (!text) {
      inputRef.current?.resizableTextArea?.textArea?.setCustomValidity('请输入问题。');
      event.currentTarget.reportValidity();
      return;
    }
    if (active.current) return;
    const request = new AbortController();
    active.current = request;
    try {
      await ask(text, request.signal);
    } finally {
      active.current = null;
    }
  }

  function changeQuestion(text) {
    inputRef.current?.resizableTextArea?.textArea?.setCustomValidity('');
    setQuestion(text);
  }

  return (
    <ConfigProvider theme={{ token: { colorPrimary: '#315d50', colorText: '#172b26', borderRadius: 8,
      fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif' } }}>
      <header className="topbar">
        <div className="brand"><span className="brand-mark"><ExperimentOutlined /></span> PROJECT<span>2</span></div>
        <span className="topbar-divider" />
        <span className="topbar-label">RAG 实验台</span>
        <span className={'service-status ' + (config?.mode === 'live' ? 'live' : '')}>
          <span aria-hidden="true" />{config?.mode === 'live' ? '百炼模式' : config?.mode === 'demo' ? '本地演示' : '连接后端'}
        </span>
      </header>

      <main className="page">
        <div className="page-title">
          <div><h1>课程资料问答</h1><p>查看向量召回、重排与模型回答。</p></div>
          <div className="data-count" role="status"><DatabaseOutlined /> {config?.chunks ? config.chunks + ' 个资料切片' : '等待索引就绪'}</div>
        </div>
        {configError && <Alert className="banner" showIcon type="error" title={configError} />}
        {config?.mode === 'demo' && <div className="demo-note">当前使用本地演示数据生成回答。填写 .env 后启动百炼模式可测试真实模型。</div>}

        <div className="workspace">
          <div className="main-column">
            <DocumentUpload ready={Boolean(config?.chunks)} onImported={() => setImportRevision(value => value + 1)} />
            <section className="card query-card" aria-labelledby="query-title">
              <form action="/api/ask" method="post" aria-labelledby="query-title" onSubmit={submit}>
                <label id="query-title" htmlFor="prompt">Prompt <span>提问</span></label>
                <Input.TextArea id="prompt" name="prompt" ref={inputRef} value={question}
                  onChange={event => changeQuestion(event.target.value)} required maxLength={maxPrompt}
                  rows={4} placeholder="输入你想在课程资料里查证的问题…" />
                <div className="query-actions">
                  <span className="char-count">{question.length} / {maxPrompt}</span>
                  {running && <Button htmlType="button" onClick={() => active.current?.abort()}>停止接收</Button>}
                  <Button type="primary" htmlType="submit" disabled={running || !config?.chunks} icon={<ArrowRightOutlined />}>检索并回答</Button>
                </div>
                <div className="examples"><span>试试这些</span>{examples.map(([label, sample]) => (
                  <Button key={label} htmlType="button" size="small" onClick={() => changeQuestion(sample)}>{label}</Button>
                ))}</div>
              </form>
            </section>

            <section className="card answer-card" aria-labelledby="answer-title">
              <div className="answer-header">
                <div><h2 id="answer-title">模型回答</h2><p>{config?.mode === 'demo' ? '本地演示' : config?.chatModel ?? '百炼模型'} · SSE</p></div>
                <span className={'run-status ' + (running ? 'working' : '')} role="status">{thinkingActive ? '模型正在思考' : stageLabels[status]}</span>
              </div>
              {error && <Alert type="error" showIcon title={error} />}
              {thinking && <ThinkingPanel text={thinking} active={thinkingActive} citations={prompt?.citations} />}
              {markdown ? (
                <AnswerMarkdown text={markdown} citations={prompt?.citations} streaming={running} />
              ) : (
                <div className="answer-empty"><FileTextOutlined /><p>{running ? '等待第一段回答…' : '回答会在此逐段显示'}</p></div>
              )}
              {prompt && <details className="context">
                <summary>查看发送给模型的上下文{Boolean(prompt.images?.length) && ` · ${prompt.images.length} 张配图`}</summary>
                <p>System</p><pre>{prompt.system}</pre>
                <p>User</p><pre>{prompt.user}</pre>
                {Boolean(prompt.images?.length) && <div className="source-gallery" aria-label="本轮上下文配图">
                  {prompt.images.map(({ image, references }) => <Picture key={image.assetSha} image={image} references={references} />)}
                </div>}
              </details>}
            </section>
          </div>

          <aside className="trace" aria-label="检索过程">
            <Results rankMode={false} hits={recall} busy={status === 'recalling'} />
            <Results rankMode hits={rerank} busy={status === 'reranking'} limit={config?.contextLimit ?? 4} demo={config?.mode === 'demo'} />
          </aside>
        </div>
      </main>
    </ConfigProvider>
  );
}

createRoot(document.getElementById('root')).render(<App />);
