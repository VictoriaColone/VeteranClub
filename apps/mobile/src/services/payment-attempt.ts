import type { PaymentAttempt } from '@stellar/core';

export function unresolvedPayment(attempts: PaymentAttempt[]): PaymentAttempt | null {
  return attempts.find(item => ['paid', 'duplicate_paid', 'late_paid'].includes(item.status))
    ?? attempts.find(item => ['creating', 'pending', 'unknown'].includes(item.status)) ?? null;
}
