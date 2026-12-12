import api from "./axios";

export const memberFeaturesKey = ["member-features"] as const;
export async function getMemberFeatures() {
    return (await api.get<{ withdrawal: boolean; adminMembers: boolean }>("/auth/member-features", {
        _authAnonymous: true,
    })).data;
}
