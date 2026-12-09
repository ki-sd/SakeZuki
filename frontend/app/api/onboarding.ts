import api from "./axios";
import type { PublicExample } from "@/types/pairing";

export const tastes = {
    SWEET: "달콤하고 부드러움", DRY: "깔끔하고 드라이함", UMAMI: "감칠맛과 깊은 맛",
    NONE: "특별한 선호 없음", UNSURE: "잘 모르겠어요",
} as const;
export const purposes = {
    PAIRING: "음식과 어울리는 사케 찾기", EXPLORING: "새로운 사케 탐색",
    NONE: "정해진 목적 없음", UNSURE: "잘 모르겠어요",
} as const;
export type Onboarding = {
    stage: "OPTIONAL" | "PROFILE" | "PREFERENCES" | "EXPERIENCE" | "VERIFICATION_PENDING" | "COMPLETE";
    version: number;
    suggestedName: string;
    displayName: string | null;
    taste: keyof typeof tastes | null;
    purpose: keyof typeof purposes | null;
    personalization: boolean;
    experienceRefreshRequired?: boolean;
    experience: { id: string; version: string; example: PublicExample } | null;
};

const path = "/user/onboarding";
export const getOnboarding = async () => (await api.get<Onboarding>(path)).data;
export const saveProfile = async (version: number, displayName: string) =>
    (await api.put<Onboarding>(path + "/profile", { version, displayName })).data;
export const savePreferences = async (
    version: number, taste: keyof typeof tastes, purpose: keyof typeof purposes, personalization: boolean,
) => (await api.put<Onboarding>(path + "/preferences", { version, taste, purpose, personalization })).data;
export const startExperience = async (version: number, exampleSlug: string) =>
    (await api.post<Onboarding>(path + "/experience", { version, exampleSlug })).data;
export const confirmExperience = async (version: number, experience: NonNullable<Onboarding["experience"]>) =>
    (await api.post<Onboarding>(path + "/experience/confirm", {
        version, experienceId: experience.id, exampleVersion: experience.version,
    })).data;
