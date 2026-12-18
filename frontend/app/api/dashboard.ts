import api from "./axios";

type Period = { today: number; last7: number; last30: number };
export type Dashboard = {
    asOfEpoch: number;
    members: { total: number; active: number; onboarded: number };
    catalog: { total: number; breweries: number; withImage: number; withoutImage: number };
    credits: { issued: number; spent: number; expired: number; valid: number };
    reviews: { pending: number; revision: number; approved: number; rejected: number };
    signups: Period;
    requests: Period;
    completed30: number;
    failed30: number;
    days: { date: string; signups: number; requests: number }[];
};

export async function getDashboard(signal: AbortSignal) {
    return (await api.get<Dashboard>("/admin/dashboard", { signal })).data;
}
