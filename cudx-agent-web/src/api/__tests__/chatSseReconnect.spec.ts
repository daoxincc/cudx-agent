import { afterEach, describe, expect, it, vi } from 'vitest'
import { streamChat } from '@/api/chat'

function createSseStream(chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  return new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk))
      }
      controller.close()
    }
  })
}

describe('streamChat SSE 续传与 resync_required 闭环（RUN-01）', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it.each([
    ['完整事件后', ''],
    ['仅收到下一条事件编号后', 'id: 3\nevent: token\ndata: {"content":"补']
  ])('%s断流时应从最后一条已交付事件续传', async (_, tail) => {
    vi.useFakeTimers()
    const fetchMock = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(
        new Response(
          createSseStream([
            'id: 1\nevent: ack\ndata: {"runId":"run-eof-1"}\n\n',
            'id: 2\nevent: token\ndata: {"content":"半截"}\n\n',
            tail
          ]),
          { status: 200, headers: { 'Content-Type': 'text/event-stream' } }
        )
      )
      .mockResolvedValueOnce(
        new Response(
          createSseStream([
            'id: 3\nevent: token\ndata: {"content":"补齐"}\n\n',
            'id: 4\nevent: done\ndata: {"totalDurationMs":100}\n\n'
          ]),
          { status: 200, headers: { 'Content-Type': 'text/event-stream' } }
        )
      )

    const received: Array<{ event: string; data: any }> = []
    const promise = streamChat({ message: 'hi' }, (event, data) => {
      received.push({ event, data })
    })

    await vi.advanceTimersByTimeAsync(1500)
    await promise

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(String(fetchMock.mock.calls[1][0])).toContain('/api/v1/chat/run-eof-1/stream?lastEventId=2')
    expect(new Headers(fetchMock.mock.calls[1][1]?.headers).get('Last-Event-ID')).toBe('2')
    expect(received[2].data.content).toBe('补齐')
    expect(received.map((r) => r.event)).toEqual(['ack', 'token', 'token', 'done'])
  })

  it.each([
    ['未收到运行标识', '', 1],
    ['三次续传均提前结束', 'id: 1\nevent: ack\ndata: {"runId":"run-retry"}\n\n', 4]
  ] as const)('%s时报告连接中断', async (_, ack, calls) => {
    vi.useFakeTimers()
    const fetchMock = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(createSseStream([ack])))
      .mockImplementation(async () => new Response(createSseStream([])))
    const failure = expect(streamChat({ message: 'hi' }, vi.fn())).rejects.toMatchObject({ kind: 'NETWORK' })
    await Promise.all([failure, vi.advanceTimersByTimeAsync(7000)])
    expect(fetchMock).toHaveBeenCalledTimes(calls)
  })

  it('最后一次续传期间用户取消时不报告异常', async () => {
    vi.useFakeTimers()
    const controller = new AbortController()
    const fetchMock = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(createSseStream(['id: 1\nevent: ack\ndata: {"runId":"run-stop"}\n\n'])))
      .mockResolvedValueOnce(new Response(createSseStream([])))
      .mockResolvedValueOnce(new Response(createSseStream([])))
      .mockImplementationOnce(async () => {
        controller.abort()
        throw new DOMException('取消', 'AbortError')
      })
    const result = expect(streamChat({ message: 'hi' }, vi.fn(), controller.signal)).resolves.toBeUndefined()
    await Promise.all([result, vi.advanceTimersByTimeAsync(7000)])
    expect(fetchMock).toHaveBeenCalledTimes(4)
  })

  it('收到 resync_required 时应立即标记终态并停止重连循环', async () => {
    vi.useFakeTimers()
    const fetchMock = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(
        new Response(
          createSseStream(['id: 1\nevent: ack\ndata: {"runId":"run-resync-1"}\n\n']),
          { status: 200, headers: { 'Content-Type': 'text/event-stream' } }
        )
      )
      .mockResolvedValueOnce(
        new Response(
          createSseStream(['event: resync_required\ndata: {"runId":"run-resync-1"}\n\n']),
          { status: 200, headers: { 'Content-Type': 'text/event-stream' } }
        )
      )

    const received: string[] = []
    const promise = streamChat({ message: 'hi' }, (event) => {
      received.push(event)
    })

    await vi.advanceTimersByTimeAsync(5000)
    await promise

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(received).toEqual(['ack', 'resync_required'])
  })
})
