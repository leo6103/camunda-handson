// Workers for the Invoice approval process (processes/invoice-approval, process id invoice-approval).
// Same rule as the order handlers: Camunda delivers at least once, so every side effect is keyed in
// the ledger. The key is the process instance, so a redelivered job never posts an invoice twice.
import { once } from './store.js';
import { fatal } from './worker-runtime.js';
import { log } from './log.js';

const erpId = () => `ERP-${String(Date.now()).slice(-8)}`;

export const invoiceHandlers = {
  // Posts the approved invoice to the ERP (simulated) and returns the ERP document number.
  'invoice-post-erp': async (job) => {
    const { invoiceNumber, totalAmount, supplier, currency = 'USD', approvalComment } = job.variables ?? {};
    if (!invoiceNumber || typeof totalAmount !== 'number') {
      return fatal(`cannot post: invoiceNumber=${JSON.stringify(invoiceNumber)} totalAmount=${JSON.stringify(totalAmount)}`);
    }
    const { value, fresh } = once('erpPostings', `post:${job.processInstanceKey}`, () => ({
      erpDocumentId: erpId(), invoiceNumber, supplier, totalAmount, currency, at: new Date().toISOString(),
    }));
    log.info(fresh ? 'invoice posted to ERP' : 'invoice already posted (redelivered job)', {
      invoiceNumber, supplier, totalAmount, erpDocumentId: value.erpDocumentId, approvalComment,
    });
    return { erpDocumentId: value.erpDocumentId, postedAt: value.at, outcome: 'POSTED' };
  },

  // Tells the supplier why the invoice was rejected (simulated e-mail).
  'invoice-notify-rejection': async (job) => {
    const { invoiceNumber, supplier, decision, approvalComment } = job.variables ?? {};
    const reason = decision?.route === 'REJECT' ? decision.reason : (approvalComment || 'Rejected by the approver');
    const { value, fresh } = once('notifications', `invoice-reject:${job.processInstanceKey}`, () => ({
      channel: 'email', to: supplier ?? 'unknown supplier', reason, at: new Date().toISOString(),
    }));
    log.info(fresh ? 'supplier notified of rejection' : 'rejection already sent (redelivered job)', { invoiceNumber, supplier, reason: value.reason });
    return { rejectionReason: value.reason, notifiedAt: value.at, outcome: 'REJECTED' };
  },
};
