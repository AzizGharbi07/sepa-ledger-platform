import { describe, expect, it, vi } from 'vitest';
import { ApiClient } from './api.service';

describe('ApiClient', () => {
  it('injects Bearer JWT and Idempotency-Key and surfaces replay header', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ id: 'tx-1', status: 'PENDING_APPROVAL' }), {
        status: 201,
        headers: {
          'Content-Type': 'application/json',
          'X-Idempotency-Replayed': 'true',
          'X-RateLimit-Remaining': '118',
          'X-RateLimit-Limit': '120',
        },
      }),
    );

    const client = new ApiClient('/api/v1', fetchMock as unknown as typeof fetch);
    client.setToken('jwt-abc');

    const result = await client.createTransfer('idem-42', {
      sourceAccountId: 'acc-1',
      beneficiaryName: 'Supplier GmbH',
      beneficiaryIban: 'DE89370400440532013000',
      amount: 500,
      currency: 'EUR',
      remittanceInfo: 'INV-42',
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [, init] = fetchMock.mock.calls[0];
    expect(init.headers.Authorization).toBe('Bearer jwt-abc');
    expect(init.headers['Idempotency-Key']).toBe('idem-42');
    expect(result.replayed).toBe(true);
    expect(result.rateLimitRemaining).toBe('118');
    expect(result.data.id).toBe('tx-1');
  });

  it('surfaces RFC 7807 ProblemDetail error codes', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 'FOUR_EYES_VIOLATION',
          detail: 'Initiator cannot approve their own SEPA transfer',
        }),
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    );

    const client = new ApiClient('/api/v1', fetchMock as unknown as typeof fetch);
    client.setToken('jwt-abc');
    await expect(client.approveTransfer('tx-1', 'ok')).rejects.toThrow('[FOUR_EYES_VIOLATION]');
  });
});
