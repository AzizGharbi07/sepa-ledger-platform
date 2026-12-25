export interface PersonaOption {
  label: string;
  tenantSlug: string;
  tenantName: string;
  userId: string;
  roles: string[];
}

export interface TokenResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  tenantId: string;
  tenantSlug: string;
  userId: string;
  roles: string[];
}

export interface TenantInfo {
  id: string;
  slug: string;
  name: string;
  defaultCurrency: string;
  dualApprovalThreshold: number;
  dailyTransferLimit: number;
  currentUserId: string;
  currentRoles: string[];
}

export interface AccountView {
  id: string;
  accountNumber: string;
  iban: string;
  name: string;
  type: 'OPERATING' | 'SETTLEMENT_CLEARING' | 'EQUITY_FUNDING' | 'FEE_REVENUE';
  currency: string;
  balance: number;
  version: number;
}

export interface PostingView {
  id: string;
  accountNumber: string;
  accountName: string;
  direction: 'DEBIT' | 'CREDIT';
  amount: number;
  balanceAfter: number;
}

export interface JournalEntryView {
  id: string;
  referenceType: string;
  referenceId: string;
  description: string;
  currency: string;
  postedBy: string;
  postedAt: string;
  postings: PostingView[];
}

export interface ReconciliationReport {
  tenantId: string;
  currency: string;
  journalEntryCount: number;
  postingCount: number;
  totalDebits: number;
  totalCredits: number;
  difference: number;
  balanced: boolean;
  checkedAt: string;
}

export interface TransferView {
  id: string;
  sourceAccountId: string;
  beneficiaryName: string;
  beneficiaryIbanMasked: string;
  amount: number;
  currency: string;
  remittanceInfo: string | null;
  status: 'PENDING_APPROVAL' | 'MANAGER_APPROVED' | 'SETTLED' | 'REJECTED' | 'CANCELLED';
  requiredApprovals: number;
  approvalsReceived: number;
  idempotencyKey: string;
  requestedBy: string;
  managerApprovedBy: string | null;
  financeApprovedBy: string | null;
  rejectedBy: string | null;
  rejectionReason: string | null;
  journalEntryId: string | null;
  createdAt: string;
}

export interface AuditLogView {
  id: string;
  eventId: string | null;
  eventType: string;
  actorId: string;
  resourceType: string;
  resourceId: string;
  summaryMasked: string;
  createdAt: string;
}

export interface OutboxStatsResponse {
  pending: number;
  published: number;
  failed: number;
  recentEvents: Array<{
    id: string;
    eventType: string;
    topic: string;
    status: string;
    retryCount: number;
    createdAt: string;
    publishedAt: string | null;
  }>;
}

export interface WebhookDeliveryView {
  id: string;
  eventId: string;
  eventType: string;
  signature: string;
  httpStatus: number | null;
  status: string;
  errorMessage: string | null;
  deliveredAt: string;
}

export interface ApiCallResult<T> {
  data: T;
  status: number;
  replayed: boolean;
  rateLimitRemaining: string | null;
  rateLimitLimit: string | null;
}

export class ApiClient {
  private token: string | null = null;

  constructor(
    private readonly baseUrl = '/api/v1',
    private readonly fetchFn: typeof fetch = (...args) => fetch(...args),
  ) {}

  setToken(token: string | null): void {
    this.token = token;
  }

  getPersonas(): Promise<ApiCallResult<PersonaOption[]>> {
    return this.request<PersonaOption[]>('/auth/personas', { method: 'GET' }, false);
  }

  issueDevToken(persona: Pick<PersonaOption, 'tenantSlug' | 'userId' | 'roles'>): Promise<ApiCallResult<TokenResponse>> {
    return this.request<TokenResponse>(
      '/auth/dev-token',
      {
        method: 'POST',
        body: JSON.stringify({
          tenantSlug: persona.tenantSlug,
          userId: persona.userId,
          roles: persona.roles,
        }),
      },
      false,
    );
  }

  getTenantMe(): Promise<ApiCallResult<TenantInfo>> {
    return this.request<TenantInfo>('/tenants/me');
  }

  getAccounts(): Promise<ApiCallResult<AccountView[]>> {
    return this.request<AccountView[]>('/accounts');
  }

  getJournalEntries(): Promise<ApiCallResult<JournalEntryView[]>> {
    return this.request<JournalEntryView[]>('/ledger/entries');
  }

  getReconciliation(): Promise<ApiCallResult<ReconciliationReport>> {
    return this.request<ReconciliationReport>('/ledger/reconciliation');
  }

  getTransfers(): Promise<ApiCallResult<TransferView[]>> {
    return this.request<TransferView[]>('/transfers');
  }

  createTransfer(
    idempotencyKey: string,
    payload: {
      sourceAccountId: string;
      beneficiaryName: string;
      beneficiaryIban: string;
      amount: number;
      currency: string;
      remittanceInfo: string;
    },
  ): Promise<ApiCallResult<TransferView>> {
    return this.request<TransferView>('/transfers', {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify(payload),
    });
  }

  approveTransfer(id: string, comment: string): Promise<ApiCallResult<TransferView>> {
    return this.request<TransferView>(`/transfers/${id}/approve`, {
      method: 'POST',
      body: JSON.stringify({ comment }),
    });
  }

  rejectTransfer(id: string, comment: string): Promise<ApiCallResult<TransferView>> {
    return this.request<TransferView>(`/transfers/${id}/reject`, {
      method: 'POST',
      body: JSON.stringify({ comment }),
    });
  }

  cancelTransfer(id: string): Promise<ApiCallResult<TransferView>> {
    return this.request<TransferView>(`/transfers/${id}/cancel`, { method: 'POST' });
  }

  getAuditLogs(): Promise<ApiCallResult<AuditLogView[]>> {
    return this.request<AuditLogView[]>('/audit-logs');
  }

  getOutboxStats(): Promise<ApiCallResult<OutboxStatsResponse>> {
    return this.request<OutboxStatsResponse>('/outbox/stats');
  }

  getWebhookDeliveries(): Promise<ApiCallResult<WebhookDeliveryView[]>> {
    return this.request<WebhookDeliveryView[]>('/webhooks/deliveries');
  }

  private async request<T>(path: string, init: RequestInit = {}, auth = true): Promise<ApiCallResult<T>> {
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      ...(init.headers as Record<string, string> | undefined),
    };
    if (auth && this.token) {
      headers['Authorization'] = `Bearer ${this.token}`;
    }

    const response = await this.fetchFn(`${this.baseUrl}${path}`, {
      ...init,
      headers,
    });

    const text = await response.text();
    const json = text ? JSON.parse(text) : null;

    if (!response.ok) {
      const detail = json?.detail || json?.title || `HTTP ${response.status}`;
      const code = json?.code ? `[${json.code}] ` : '';
      throw new Error(`${code}${detail}`);
    }

    return {
      data: json as T,
      status: response.status,
      replayed: response.headers.get('X-Idempotency-Replayed') === 'true',
      rateLimitRemaining: response.headers.get('X-RateLimit-Remaining'),
      rateLimitLimit: response.headers.get('X-RateLimit-Limit'),
    };
  }
}
