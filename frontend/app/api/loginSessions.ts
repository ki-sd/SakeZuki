import api from "./axios";
import { changeLoginSessions } from "./auth";

export type LoginSession = {
    id: string;
    loginMethod: string;
    createdAt: number | null;
    lastRefreshAt: number | null;
    expiresAt: number;
    browser: string;
    operatingSystem: string;
};
type LoginSessions = { current: LoginSession; others: LoginSession[] };
type Change = { revoked: number; currentRevoked: boolean };

export const readLoginSessions = async () => (await api.get<LoginSessions>("/auth/sessions")).data;
export const revokeLoginSession = (id: string) => changeLoginSessions<Change>(
    "/sessions/" + encodeURIComponent(id), undefined, "DELETE");
export const revokeLoginSessions = (includeCurrent: boolean) => changeLoginSessions<Change>(
    includeCurrent ? "/sessions/revoke-all" : "/sessions/revoke-others", { confirmed: true });
