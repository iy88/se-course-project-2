import { EventSourceParserStream } from 'eventsource-parser/stream';
import { create } from 'zustand';

const initial = {
  status: 'idle', recall: null, rerank: null, prompt: null, markdown: '', thinking: '', error: null,
};

export const useRun = create(() => initial);

export async function ask(question, signal) {
  useRun.setState({ ...initial, status: 'recalling' });
  const update = useRun.setState;
  try {
    const response = await fetch('/api/ask', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify({ prompt: question }),
      signal,
    });
    if (!response.ok) {
      throw new Error(response.status === 503 ? '索引正在初始化，请稍后重试。' : `问答请求失败（HTTP ${response.status}）。`);
    }
    if (!response.headers.get('content-type')?.startsWith('text/event-stream') || !response.body) {
      throw new Error('服务端没有返回 SSE 流。');
    }
    const stream = response.body.pipeThrough(new TextDecoderStream()).pipeThrough(new EventSourceParserStream());
    const reader = stream.getReader();
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (signal.aborted) break;
        const data = JSON.parse(value.data);
        switch (value.event) {
          case 'stage': break;
          case 'recall': update({ recall: data, status: 'reranking' }); break;
          case 'rerank': update({ rerank: data }); break;
          case 'context': update({ prompt: data, status: 'generating' }); break;
          case 'thinking': update(state => ({ thinking: state.thinking + data.text })); break;
          case 'delta': update(state => ({ markdown: state.markdown + data.text })); break;
          case 'done': update({ status: 'done' }); return;
          case 'error': throw new Error(data.message);
        }
      }
    } finally {
      await reader.cancel().catch(() => {});
      reader.releaseLock();
    }
    if (!signal.aborted) throw new Error('SSE 提前断开，可以重新提交问题。');
    update({ status: 'cancelled' });
  } catch (error) {
    if (signal.aborted) update({ status: 'cancelled' });
    else update({ status: 'error', error: error instanceof Error ? error.message : '问答失败。' });
  }
}
