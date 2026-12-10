import { useAuth } from '@/features/auth/use-auth'
import { NamespaceEnrollment } from '@/features/namespace-enrollment/namespace-enrollment'

export function AdminNamespaceEnrollmentPage() {
  const { user, error } = useAuth()
  return !error && user?.userId ? <NamespaceEnrollment actorId={user.userId} /> : null
}
