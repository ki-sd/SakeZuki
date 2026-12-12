import axios from "axios";
import api from "./axios";

export type Member = { memberNo: number; email: string | null; roles: string[]; onboardingRequired?: boolean };
type Tokens = { accessToken: string; tokenType: string; expiresIn: number };
export type AuthState = {
    status: "loading" | "authenticated" | "anonymous"; member: Member | null; generation: number;
    logoutUnconfirmed?: boolean;
    sessionRevoked?: boolean;
};
type Session = { generation: number; memberNo: number | null };
let state: AuthState = { status: "loading", member: null, generation: 0 };
let accessToken: string | null = null;
let sessionAbort = new AbortController();
let refreshRequest: { generation: number; promise: Promise<void> } | null = null;
let bootstrapRequest: Promise<void> | null = null;
let oauthRequest: { generation: number; promise: Promise<void> } | null = null;
let expiredFrom: number | null = null;
let localLock: Promise<unknown> = Promise.resolve();
const listeners = new Set<() => void>();
const transport = axios.create({ baseURL: "/api/auth", timeout: 10000, withCredentials: true });
const serverState = state;
const pendingLogoutKey = "sakezuki-logout-unconfirmed";

// A reload in this tab must not restore a cookie whose revocation is unconfirmed.
function pendingLogout(update?: "set" | "clear") {
    try {
        if (update === "set") sessionStorage.setItem(pendingLogoutKey, "1");
        if (update === "clear") sessionStorage.removeItem(pendingLogoutKey);
        return !update && sessionStorage.getItem(pendingLogoutKey) === "1";
    } catch {
        return false;
    }
}

export function captureSession(): Session {
    return { generation: state.generation, memberNo: state.member?.memberNo ?? null };
}

export function requireSession(session: Session) {
    if (session.generation !== state.generation || session.memberNo !== (state.member?.memberNo ?? null))
        throw new SessionEnded();
}

export class SessionEnded extends Error {
    constructor() { super("인증 세션이 변경되었습니다."); }
}

declare module "axios" {
    interface AxiosRequestConfig {
        _authSession?: Session;
        _authRetried?: boolean;
        _authCallerSignal?: AbortSignal;
        _authAnonymous?: boolean;
        _authRelease?: () => void;
    }
}

function publish(member: Member | null, generation = state.generation, logoutUnconfirmed = false, sessionRevoked = false) {
    state = { status: member ? "authenticated" : "anonymous", member, generation, logoutUnconfirmed, sessionRevoked };
    listeners.forEach(listener => listener());
}

function endSession(expired = false, revoked = false) {
    expiredFrom = expired ? state.generation : null;
    accessToken = null;
    const previous = sessionAbort;
    sessionAbort = new AbortController();
    publish(null, state.generation + 1, false, revoked);
    previous.abort();
    return state.generation;
}

let accountChanges: BroadcastChannel | undefined;
function accountChannel() {
    if (typeof window !== "undefined" && typeof BroadcastChannel !== "undefined")
        return accountChanges ??= new BroadcastChannel("sakezuki-account-change");
}

// Other tabs close private views when a tab starts changing the shared authentication cookie.
export function watchAccountChanges() {
    const channel = accountChannel();
    const invalidate = (event: MessageEvent) => {
        if (event.data === "account-change") endSession();
        if (event.data === "session-revoked") endSession(false, true);
    };
    channel?.addEventListener("message", invalidate);
    return () => channel?.removeEventListener("message", invalidate);
}

export function watchSessionListChanges(update: () => void) {
    const channel = accountChannel();
    const receive = (event: MessageEvent) => { if (event.data === "sessions-changed") update(); };
    channel?.addEventListener("message", receive);
    return () => channel?.removeEventListener("message", receive);
}

function requireGeneration(generation: number) {
    if (generation !== state.generation) throw new SessionEnded();
}

export const authStore = {
    subscribe(listener: () => void) { listeners.add(listener); return () => { listeners.delete(listener); }; },
    snapshot: () => state,
    serverSnapshot: () => serverState,
};

async function locked<T>(operation: () => Promise<T>): Promise<T> {
    if (typeof navigator !== "undefined" && navigator.locks)
        return navigator.locks.request("sakezuki-auth", operation);
    const next = localLock.then(operation, operation);
    localLock = next.catch(() => undefined);
    return next;
}

// Keep the cookie-changing transport under the lock even if its UI session is invalidated.
async function post<T>(path: string, data?: unknown, check?: () => void): Promise<T> {
    check?.();
    const csrf = (await transport.get<{ token: string; headerName: string }>("/csrf")).data;
    check?.();
    return (await transport.post<T>(path, data, { headers: { [csrf.headerName]: csrf.token } })).data;
}

async function accept(tokens: Tokens, session: Session) {
    requireGeneration(session.generation);
    const candidate = tokens.accessToken;
    const member = (await transport.get<Member>("/api/user/me", {
        baseURL: "/", headers: { Authorization: `Bearer ${candidate}` },
    })).data;
    requireGeneration(session.generation);
    if (!Number.isSafeInteger(member.memberNo) || member.memberNo < 1 ||
        (session.memberNo !== null && session.memberNo !== member.memberNo)) throw new SessionEnded();
    accessToken = candidate;
    publish(member);
}

export function refresh(session = captureSession()): Promise<void> {
    return refreshSession(session, false);
}

function refreshSession(session: Session, initializing: boolean): Promise<void> {
    requireSession(session);
    if (refreshRequest?.generation === session.generation) return refreshRequest.promise;
    const promise = locked(async () => {
        try {
            await accept(await post<Tokens>("/refresh", undefined, () => requireSession(session)), session);
        } catch (error) {
            if (state.generation === session.generation) {
                // The initial anonymous generation can already own public reads.
                if (initializing && session.generation === 0 && session.memberNo === null &&
                    state.status === "loading" && state.member === null && accessToken === null) publish(null);
                else endSession(!(error instanceof SessionEnded));
            }
            throw error;
        }
    }).finally(() => {
        if (refreshRequest?.promise === promise) refreshRequest = null;
    });
    refreshRequest = { generation: session.generation, promise };
    return promise;
}

export function bootstrap(): Promise<void> {
    if (!bootstrapRequest) {
        const logoutUnconfirmed = pendingLogout();
        if (state.generation !== 0 || logoutUnconfirmed || ["/oauth/callback", "/signup/social"].includes(window.location.pathname)) {
            if (state.status === "loading") publish(null, state.generation, logoutUnconfirmed);
            bootstrapRequest = Promise.resolve();
        } else bootstrapRequest = refreshSession(captureSession(), true).catch(() => undefined);
    }
    return bootstrapRequest;
}

function authenticate(path: string, data?: unknown) {
    const generation = endSession();
    accountChannel()?.postMessage("account-change");
    const session = captureSession();
    return locked(async () => {
        await accept(await post<Tokens>(path, data, () => requireGeneration(generation)), session);
        if (state.generation === generation) pendingLogout("clear");
    });
}

export function login(email: string, password: string) {
    return authenticate("/login", { email, password });
}

export function completeOAuth() {
    if (oauthRequest?.generation === state.generation) return oauthRequest.promise;
    const promise = authenticate("/social/token");
    oauthRequest = { generation: state.generation, promise };
    return promise;
}

export function emailSignup(data: {
    email: string; name: string; password: string; passwordConfirmation: string; phone?: string;
    termsVersion: string; privacyVersion: string; termsAccepted: boolean; privacyAccepted: boolean;
}) {
    return authenticate("/signup", data);
}

export function demoLogin() {
    return authenticate("/demo");
}

export function socialSignup(data: { name: string; phone?: string; termsVersion: string; privacyVersion: string; termsAccepted: boolean; privacyAccepted: boolean }) {
    return authenticate("/social/signup", data);
}

export function logout() {
    const generation = endSession();
    pendingLogout("set");
    accountChannel()?.postMessage("account-change");
    return locked(async () => {
        try {
            await post("/logout", undefined, () => requireGeneration(generation));
            if (state.generation === generation) pendingLogout("clear");
        } catch (error) {
            if (state.generation === generation) publish(null, generation, true);
            throw error;
        }
    });
}

// These responses may clear the shared cookie. Keep them under the auth lock and never replay a mutation.
export function changeLoginSessions<T extends { currentRevoked?: boolean }>(path: string, data?: object, method = "POST") {
    const session = captureSession();
    return locked(async () => {
        requireSession(session);
        const csrf = (await transport.get<{ token: string; headerName: string }>("/csrf")).data;
        requireSession(session);
        if (!accessToken || session.memberNo === null) throw new SessionEnded();
        const result = (await transport.request<T>({
            method, url: path, data, headers: { [csrf.headerName]: csrf.token, Authorization: `Bearer ${accessToken}` },
        })).data;
        requireSession(session);
        if (result.currentRevoked) {
            endSession(false, true);
            accountChannel()?.postMessage("session-revoked");
        } else accountChannel()?.postMessage("sessions-changed");
        return result;
    });
}

type WithdrawalReceipt = { receipt: string; expiresAt: number };

async function verifyWithdrawalReceipt(proof: WithdrawalReceipt) {
    if (Date.now() >= proof.expiresAt * 1000) return false;
    try {
        return (await post<{ accepted: boolean }>("/account-security/withdrawal/receipt", { receipt: proof.receipt },
            () => {
                if (Date.now() >= proof.expiresAt * 1000) throw new Error("Receipt expired");
            })).accepted === true;
    } catch {
        return false;
    }
}

function closeWithdrawnSession(session: Session) {
    if (session.generation !== state.generation || session.memberNo !== state.member?.memberNo) return;
    endSession(false, true);
    pendingLogout("clear");
    accountChannel()?.postMessage("session-revoked");
}

export function submitWithdrawal(id: string, proof: WithdrawalReceipt, session: Session) {
    return locked(async () => {
        requireSession(session);
        const csrf = (await transport.get<{ token: string; headerName: string }>("/csrf")).data;
        requireSession(session);
        if (!accessToken || session.memberNo === null) throw new SessionEnded();
        let accepted: boolean;
        try {
            // 쿠키를 바꾸는 확정 요청은 재실행하지 않는다. 결과가 모호하면 Bearer 없이 접수만 조회한다.
            accepted = (await transport.post<{ accepted: boolean }>(
                "/account-security/withdrawal/" + encodeURIComponent(id) + "/confirm", { consent: true },
                { headers: { [csrf.headerName]: csrf.token, Authorization: `Bearer ${accessToken}` } },
            )).data.accepted === true;
        } catch (error) {
            const status = axios.isAxiosError(error) ? error.response?.status : undefined;
            if (status !== undefined && status >= 400 && status < 500 && status !== 401) throw error;
            accepted = await verifyWithdrawalReceipt(proof);
        }
        if (accepted) closeWithdrawnSession(session);
        return accepted;
    });
}

export function checkWithdrawalReceipt(proof: WithdrawalReceipt, session: Session) {
    return locked(async () => {
        const accepted = await verifyWithdrawalReceipt(proof);
        if (accepted) closeWithdrawnSession(session);
        return accepted;
    });
}

export async function signupInfo() {
    const session = captureSession();
    const { data } = await transport.get<{ provider: "GOOGLE" | "NAVER"; email: string | null; name: string | null }>("/social/signup-info");
    requireSession(session);
    return data;
}
export async function signupPolicy() {
    return (await transport.get<{ termsVersion: string; privacyVersion: string; termsUrl: string; privacyUrl: string; emailEnabled: boolean; socialEnabled: boolean; initialCreditOnSignup: boolean; demoEnabled: boolean; naverLoginEnabled?: boolean; naverSignupEnabled?: boolean }>("/signup-policy")).data;
}

export function errorMessage(error: unknown) {
    if (axios.isAxiosError(error)) {
        if (typeof error.response?.data === "string") return error.response.data;
        if (typeof error.response?.data?.message === "string") return error.response.data.message;
        if (!error.response) return "서버에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.";
    }
    return "요청을 처리하지 못했습니다. 다시 시도해 주세요.";
}

export function safeReturnTo(value: string | null) {
    if (!value || !value.startsWith("/") || value.startsWith("//") || /[\\\s]/.test(value)) return "/sake";
    // 인코딩된 구분자와 점 경로까지 정규화해 로그인 복귀 루프·외부 이동 해석 차이를 줄인다.
    if (/%(?:2f|5c|00|0a|0d)/i.test(value)) return "/sake";
    try {
        const url = new URL(value, "https://sakezuki.invalid");
        const path = decodeURIComponent(url.pathname).replace(/\/+$/, "");
        if (url.origin !== "https://sakezuki.invalid" || ["/login", "/oauth/callback", "/signup/social"].includes(path)) return "/sake";
        return url.pathname + url.search + url.hash;
    } catch { return "/sake"; }
}

export function onboardingDestination(destination: string) {
    return authStore.snapshot().member?.onboardingRequired ? "/onboarding" : destination;
}

export function finishDestination() {
    const result = safeReturnTo(sessionStorage.getItem("authReturnTo"));
    sessionStorage.removeItem("authReturnTo");
    return result;
}

function publicRead(config: { method?: string; url?: string }) {
    return config.method === "get" &&
        /^\/(?:sake\/(?:list|search|[0-9]+)|examples\/recommendations(?:\/[a-zA-Z0-9-]+)?)$/.test(config.url ?? "");
}

function requireOrigin(config: import("axios").AxiosRequestConfig) {
    const origin = config._authSession;
    if (!origin || origin.generation !== state.generation || config.signal?.aborted || config._authCallerSignal?.aborted) throw new SessionEnded();
    // An anonymous public read may finish after initial session restoration in the same generation.
    if (origin.memberNo !== null || !publicRead(config)) requireSession(origin);
}

function bindRequestSignal(config: import("axios").AxiosRequestConfig) {
    config._authRelease?.();
    config._authRelease = undefined;
    const caller = config._authCallerSignal;
    const session = sessionAbort.signal;
    if (!caller) return session;
    if (typeof AbortSignal.any === "function") return AbortSignal.any([caller,session]);

    const merged = new AbortController();
    const release = () => {
        caller.removeEventListener("abort",abort);
        session.removeEventListener("abort",abort);
    };
    const abort = () => { release(); merged.abort(); };
    if (caller.aborted || session.aborted) abort();
    else {
        caller.addEventListener("abort",abort,{ once: true });
        session.addEventListener("abort",abort,{ once: true });
        config._authRelease = release;
    }
    return merged.signal;
}

api.interceptors.request.use(config => {
    if (!config._authSession) {
        config._authSession = captureSession();
        config._authCallerSignal = config.signal as AbortSignal | undefined;
    }
    requireOrigin(config);
    config.signal = bindRequestSignal(config);
    if (accessToken && config._authSession.memberNo !== null && !config._authAnonymous)
        config.headers.set("Authorization", `Bearer ${accessToken}`);
    else config.headers.delete("Authorization");
    return config;
}, error => { throw error; }, { synchronous: true });

api.interceptors.response.use(response => {
    response.config._authRelease?.();
    requireOrigin(response.config);
    return response;
}, async error => {
    const config = error.config as import("axios").InternalAxiosRequestConfig | undefined;
    if (!config) throw error;
    config._authRelease?.();
    requireOrigin(config);
    const origin = config._authSession!;
    const bearer = config.headers.get("Authorization");
    if (axios.isCancel(error) || error.response?.status !== 401 || !bearer || config._authRetried) throw error;
    config._authRetried = true;
    if (bearer === `Bearer ${accessToken}`) {
        try { await refresh(origin); }
        catch (refreshError) {
            if (expiredFrom === origin.generation && state.generation === origin.generation + 1 &&
                !config._authCallerSignal?.aborted && publicRead(config)) {
                return api({ ...config, signal: config._authCallerSignal, _authSession: captureSession(), _authAnonymous: true });
            }
            throw refreshError;
        }
    }
    requireOrigin(config);
    if (!accessToken) throw error;
    return api(config);
});

export function acceptOnboardingCompletion(session: Session) {
    requireSession(session);
    if (state.member) publish({ ...state.member, onboardingRequired: false });
}
