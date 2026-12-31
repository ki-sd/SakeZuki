import { notFound } from "next/navigation";
import RecommendationDetails from "@/components/admin/RecommendationDetails";

export default async function RecommendationPage({ params }: { params: Promise<{ id: string }> }) {
    const { id } = await params;
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) notFound();
    return <RecommendationDetails id={id.toLowerCase()} />;
}
