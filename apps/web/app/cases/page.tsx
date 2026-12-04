import { CasesPage } from "@/components/cases/cases-page"

export default async function CasesRoute({
  searchParams,
}: {
  searchParams: Promise<{ caseId?: string; customerId?: string }>
}) {
  const { caseId, customerId } = await searchParams
  return <CasesPage initialCaseId={caseId} initialCustomerId={customerId} />
}
