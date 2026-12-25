import { CommonModule } from '@angular/common';
import { Component, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import {
  AccountView,
  ApiClient,
  AuditLogView,
  JournalEntryView,
  OutboxStatsResponse,
  PersonaOption,
  ReconciliationReport,
  TenantInfo,
  TransferView,
  WebhookDeliveryView,
} from './services/api.service';
import { formatEur, isValidIban } from './utils/iban';

type ActiveTab = 'ledger' | 'transfers' | 'approvals' | 'observability';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css',
})
export class AppComponent implements OnInit {
  private readonly api = new ApiClient('/api/v1');

  personas: PersonaOption[] = [];
  selectedPersonaIndex = 0;
  tenant: TenantInfo | null = null;
  accounts: AccountView[] = [];
  journalEntries: JournalEntryView[] = [];
  reconciliation: ReconciliationReport | null = null;
  transfers: TransferView[] = [];
  auditLogs: AuditLogView[] = [];
  outboxStats: OutboxStatsResponse | null = null;
  webhookDeliveries: WebhookDeliveryView[] = [];

  activeTab: ActiveTab = 'ledger';
  loading = false;
  errorBanner: string | null = null;
  statusBanner: string | null = null;
  rateLimitInfo = '—';

  // Transfer & Idempotency Lab form state
  formSourceAccountId = '';
  formBeneficiaryName = 'Darmstadt Cloud Services GmbH';
  formBeneficiaryIban = 'DE89370400440532013000';
  formAmount = 2500;
  formRemittanceInfo = 'INV-2026-1042 Infrastructure';
  formIdempotencyKey = this.generateKey();
  lastReplayState: 'fresh' | 'replayed' | null = null;
  approvalComment = 'Verified invoice & funds';

  ngOnInit(): void {
    void this.bootstrap();
  }

  async bootstrap(): Promise<void> {
    this.loading = true;
    this.errorBanner = null;
    try {
      const res = await this.api.getPersonas();
      this.personas = res.data;
      if (this.personas.length > 0) {
        await this.switchPersona(0);
      }
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Unable to reach backend API';
    } finally {
      this.loading = false;
    }
  }

  async switchPersona(index: number): Promise<void> {
    this.selectedPersonaIndex = index;
    const persona = this.personas[index];
    if (!persona) {
      return;
    }
    this.clearBanners();
    this.loading = true;
    try {
      const tokenRes = await this.api.issueDevToken(persona);
      this.api.setToken(tokenRes.data.accessToken);
      await this.refreshAll();
      this.statusBanner = `Switched session to ${persona.label} (RS256 JWT)`;
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Failed to issue JWT token';
    } finally {
      this.loading = false;
    }
  }

  async refreshAll(): Promise<void> {
    try {
      const [me, accounts, entries, recon, transfers, audits, outbox, deliveries] = await Promise.all([
        this.api.getTenantMe(),
        this.api.getAccounts(),
        this.api.getJournalEntries(),
        this.api.getReconciliation(),
        this.api.getTransfers(),
        this.api.getAuditLogs(),
        this.api.getOutboxStats(),
        this.api.getWebhookDeliveries(),
      ]);
      this.tenant = me.data;
      this.accounts = accounts.data;
      this.journalEntries = entries.data;
      this.reconciliation = recon.data;
      this.transfers = transfers.data;
      this.auditLogs = audits.data;
      this.outboxStats = outbox.data;
      this.webhookDeliveries = deliveries.data;

      if (me.rateLimitRemaining !== null && me.rateLimitLimit !== null) {
        this.rateLimitInfo = `${me.rateLimitRemaining} / ${me.rateLimitLimit}`;
      }
      const operating = this.accounts.find((a) => a.type === 'OPERATING');
      if (operating) {
        this.formSourceAccountId = operating.id;
      }
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Failed to load workspace data';
    }
  }

  async submitTransfer(reuseKey = false): Promise<void> {
    this.clearBanners();
    if (!reuseKey && this.lastReplayState === 'replayed') {
      this.lastReplayState = null;
    }
    if (!isValidIban(this.formBeneficiaryIban)) {
      this.errorBanner = '[INVALID_IBAN] Please enter a valid ISO 13616 SEPA IBAN (MOD-97 checksum).';
      return;
    }
    if (!this.formSourceAccountId) {
      this.errorBanner = 'No OPERATING account available for this tenant.';
      return;
    }

    try {
      const res = await this.api.createTransfer(this.formIdempotencyKey, {
        sourceAccountId: this.formSourceAccountId,
        beneficiaryName: this.formBeneficiaryName,
        beneficiaryIban: this.formBeneficiaryIban,
        amount: Number(this.formAmount),
        currency: 'EUR',
        remittanceInfo: this.formRemittanceInfo,
      });
      this.lastReplayState = res.replayed ? 'replayed' : 'fresh';
      this.statusBanner = res.replayed
        ? `Idempotency REPLAYED from Redis (X-Idempotency-Replayed: true) — Transfer ${res.data.id.slice(0, 8)} not duplicated.`
        : `Created SEPA transfer ${res.data.id.slice(0, 8)} (${res.data.requiredApprovals} approval${res.data.requiredApprovals > 1 ? 's' : ''} required).`;
      await this.refreshAll();
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Failed to submit transfer';
    }
  }

  regenerateKey(): void {
    this.formIdempotencyKey = this.generateKey();
    this.lastReplayState = null;
  }

  async approve(transfer: TransferView): Promise<void> {
    this.clearBanners();
    try {
      const res = await this.api.approveTransfer(transfer.id, this.approvalComment);
      this.statusBanner =
        res.data.status === 'SETTLED'
          ? `Transfer ${transfer.id.slice(0, 8)} SETTLED into double-entry ledger.`
          : `Step 1 approval recorded — awaiting distinct FINANCE_ADMIN.`;
      await this.refreshAll();
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Approval blocked';
    }
  }

  async reject(transfer: TransferView): Promise<void> {
    this.clearBanners();
    try {
      await this.api.rejectTransfer(transfer.id, this.approvalComment || 'Rejected by approver');
      this.statusBanner = `Transfer ${transfer.id.slice(0, 8)} rejected.`;
      await this.refreshAll();
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Reject failed';
    }
  }

  async cancel(transfer: TransferView): Promise<void> {
    this.clearBanners();
    try {
      await this.api.cancelTransfer(transfer.id);
      this.statusBanner = `Transfer ${transfer.id.slice(0, 8)} cancelled.`;
      await this.refreshAll();
    } catch (err) {
      this.errorBanner = err instanceof Error ? err.message : 'Cancel failed';
    }
  }

  get operatingBalance(): number {
    return this.accounts.find((a) => a.type === 'OPERATING')?.balance ?? 0;
  }

  get clearingBalance(): number {
    return this.accounts.find((a) => a.type === 'SETTLEMENT_CLEARING')?.balance ?? 0;
  }

  get pendingQueueCount(): number {
    return this.transfers.filter((t) => t.status === 'PENDING_APPROVAL' || t.status === 'MANAGER_APPROVED').length;
  }

  get formIbanValid(): boolean {
    return isValidIban(this.formBeneficiaryIban);
  }

  eur(value: number | string | null | undefined): string {
    return formatEur(value);
  }

  hasRole(role: string): boolean {
    return this.tenant?.currentRoles.includes(role) ?? false;
  }

  isSelfInitiated(transfer: TransferView): boolean {
    return this.tenant?.currentUserId === transfer.requestedBy;
  }

  private clearBanners(): void {
    this.errorBanner = null;
    this.statusBanner = null;
  }

  private generateKey(): string {
    const rand = Math.random().toString(36).slice(2, 10);
    return `sepa-${Date.now().toString(36)}-${rand}`;
  }
}
