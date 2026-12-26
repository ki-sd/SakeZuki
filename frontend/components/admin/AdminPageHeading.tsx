import type { ReactNode } from "react";

export default function AdminPageHeading({ title, description, action, children }: {
    title: string; description?: string; action?: ReactNode; children?: ReactNode;
}) {
    return <header className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 space-y-1">
            <h1 className="text-2xl font-semibold">{title}</h1>
            {description && <p className="text-sm text-stone-600">{description}</p>}
            {children}
        </div>
        {action}
    </header>;
}
