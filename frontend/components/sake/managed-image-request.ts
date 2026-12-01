const MAX_ACTIVE = 3;
const MAX_PENDING = 48;
const MAX_ATTEMPTS = 4;
const LOAD_BUDGET_MS = 15_000;

interface QueueEntry {
    signal: AbortSignal;
    start: () => void;
}

type ImageReply = {
    status: number;
    retryAfter?: string | null;
    retry?: boolean;
    blob?: Blob;
};

const pending: QueueEntry[] = [];
let active = 0;

function drain() {
    while (active < MAX_ACTIVE && pending.length) {
        const entry = pending.shift()!;
        if (!entry.signal.aborted) entry.start();
    }
}

function queued<T>(signal: AbortSignal, request: () => Promise<T>): Promise<T> {
    return new Promise((resolve, reject) => {
        signal.throwIfAborted();
        if (pending.length >= MAX_PENDING) throw new Error("Managed image queue is full");
        const entry: QueueEntry = {signal, start: () => {
            signal.removeEventListener("abort", abort);
            active++;
            void Promise.resolve().then(request).then(resolve, reject).finally(() => {
                active--;
                drain();
            });
        }};
        const abort = () => {
            const index = pending.indexOf(entry);
            if (index !== -1) pending.splice(index, 1);
            reject(signal.reason);
        };
        pending.push(entry);
        signal.addEventListener("abort", abort, {once: true});
        // Let Strict Mode's setup/cleanup discard its first queued effect before it opens a connection.
        if (active < MAX_ACTIVE) queueMicrotask(drain);
    });
}

function retryDelay(attempt: number, retryAfter: string | null | undefined) {
    const delay = 250 * 2 ** attempt + Math.random() * 100;
    const value = retryAfter?.trim();
    if (!value) return delay;
    const serverDelay = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - Date.now();
    if (Number.isNaN(serverDelay)) return delay;
    return Math.max(delay, serverDelay + Math.random() * 100);
}

function wait(delay: number, signal: AbortSignal): Promise<void> {
    return new Promise((resolve, reject) => {
        signal.throwIfAborted();
        const timer = setTimeout(() => {
            signal.removeEventListener("abort", abort);
            resolve();
        }, delay);
        const abort = () => {
            clearTimeout(timer);
            reject(signal.reason);
        };
        signal.addEventListener("abort", abort, {once: true});
    });
}

export function isManagedImageMime(type: string) {
    return type === "image/png" || type === "image/jpeg";
}

export async function loadManagedImage(caller: AbortSignal,
                                       request: (signal: AbortSignal) => Promise<ImageReply>): Promise<Blob | undefined> {
    caller.throwIfAborted();
    const controller = new AbortController();
    const signal = controller.signal;
    const abort = () => controller.abort(caller.reason);
    caller.addEventListener("abort", abort, {once: true});
    const deadline = performance.now() + LOAD_BUDGET_MS;
    const budget = setTimeout(() => controller.abort(), LOAD_BUDGET_MS);
    try {
        for (let attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            const reply = await queued(signal, () => {
                signal.throwIfAborted();
                return request(signal);
            });
            signal.throwIfAborted();
            if (reply.status === 200) return reply.blob && isManagedImageMime(reply.blob.type) ? reply.blob : undefined;
            if (reply.status !== 503 || reply.retry === false || attempt + 1 === MAX_ATTEMPTS) return;
            const delay = retryDelay(attempt, reply.retryAfter);
            if (performance.now() + delay >= deadline) return;
            await wait(delay, signal);
        }
    } finally {
        clearTimeout(budget);
        caller.removeEventListener("abort", abort);
    }
}
