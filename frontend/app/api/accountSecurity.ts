import api from "./axios";
import { captureSession, changeLoginSessions, requireSession } from "./auth";

export type Provider = "GOOGLE" | "NAVER";
export type Intent = {
    id: string;
    provider: Provider;
    operation: "LINK" | "UNLINK";
    stage: "REAUTH_REQUIRED" | "REAUTH_OAUTH" | "REAUTH_RUNNING" | "PROVED" | "LINK_OAUTH" | "LINK_RUNNING"
        | "CONFIRM" | "DONE" | "CANCELLED" | "EXPIRED";
    expiresAt: number;
};
export type AccountSecurity = {
    enabled: boolean;
    password: boolean;
    googleReauthentication: boolean;
    methods: { provider: Provider; connected: number; available: boolean; unlinkAllowed: boolean }[];
    intents: Intent[];
};

const root = "/auth/account-security";
export const readAccountSecurity = async () => (await api.get<AccountSecurity>(root)).data;

async function change<T>(path: string, data?: object, method = "POST") {
    const session = captureSession();
    const csrf = (await api.get<{ token: string; headerName: string }>("/auth/csrf")).data;
    requireSession(session);
    return (await api.request<T>({
        method, url: root + path, data, headers: { [csrf.headerName]: csrf.token }, _authSession: session,
    })).data;
}

export const createAccountIntent = (operation: Intent["operation"], provider: Provider) =>
    change<Intent>("/intents", { operation, provider });
export const provePassword = (id: string, password: string) => change<Intent>("/intents/" + id + "/password", { password });
export const prepareSocial = (id: string, reauth: boolean, provider: Provider) =>
    change<{ path: string }>("/intents/" + id + "/oauth", { reauth, provider });
export const confirmAccountIntent = (id: string) => change<Intent>("/intents/" + id + "/confirm", { consent: true });
export const confirmUnlink = (id: string) => changeLoginSessions<Intent & { currentRevoked?: boolean }>(
    "/account-security/intents/" + id + "/confirm", { consent: true });
export const stopAccountIntent = (id: string) => change<Intent>("/intents/" + id, undefined, "DELETE");

export type Withdrawal = { id: string; receipt: string; expiresAt: number };
export type WithdrawalStage = "REAUTH_REQUIRED" | "REAUTH_OAUTH" | "REAUTH_RUNNING" | "PROVED" | "CANCELLED" | "EXPIRED";
export const startWithdrawal = () => change<Withdrawal>("/withdrawal");
export const readWithdrawal = async (id: string) =>
    (await api.get<{ stage: WithdrawalStage }>(root + "/withdrawal/" + encodeURIComponent(id))).data;
