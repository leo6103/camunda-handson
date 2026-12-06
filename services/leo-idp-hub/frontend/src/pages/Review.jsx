import { useEffect, useState } from 'react';
import {
  Grid, Column, Stack, Button, TextInput, Select, SelectItem, Tag, InlineNotification,
} from '@carbon/react';
import { Checkmark, Save } from '@carbon/icons-react';
import { api, download } from '../api.js';
import { useApp } from '../App.jsx';
import { Evidence, show } from './Extract.jsx';

/**
 * The review queue: extractions with a flagged value (unsure, quote not in the document, breaks a field's
 * rules, required but empty). A person fixes the values next to the document; the values they settle on can
 * become the document's test case in one click. Not in Camunda Hub.
 */
/**
 * What each connector error means for the reviewer: a label for the list, what happened, what to do, and whether the
 * file can be shown at all (a damaged PDF cannot, anywhere).
 */
const FAILURES = {
  PDF_UNREADABLE: { label: 'damaged file, cannot be opened', title: 'The file is damaged',
    hint: 'It cannot be opened, here or anywhere else, so there is nothing to read. Ask the sender for a new copy, then mark it as reviewed with the values left blank.', viewable: false },
  NO_TEXT_LAYER: { label: 'scan, read it by eye', title: 'A scan, no text to read',
    hint: 'Fast extract reads the text of a PDF and this one is only an image. It shows on the right: type the values. To read scans automatically, switch the template to the Multimodal engine.', viewable: true },
  UNSUPPORTED_DOCUMENT: { label: 'image, read it by eye', title: 'An image, not a PDF',
    hint: 'Fast extract reads PDFs only. The image shows on the right: type the values, or switch the template to the Multimodal engine.', viewable: true },
  OPENAI_ERROR: { label: 'model error, document is fine', title: 'The model did not answer',
    hint: 'Nothing is wrong with the document (on the right). Type the values, or extract it again once the model works.', viewable: true },
  OPENAI_UNREACHABLE: { label: 'model unreachable, document is fine', title: 'The model could not be reached',
    hint: 'Nothing is wrong with the document (on the right). Type the values, or extract it again later.', viewable: true },
  MODEL_ANSWER_INVALID: { label: 'unusable answer, document is fine', title: 'The model gave an unusable answer',
    hint: 'Nothing is wrong with the document (on the right). Type the values, or extract it again.', viewable: true },
};
const failureOf = (r) => FAILURES[r?.errorCode] ?? { label: 'extraction failed', title: 'The extraction failed',
  hint: 'Read the document on the right and type the values; blank means the document has none.', viewable: true };

export default function Review({ project, documents, reload, reviewQueue, reloadReview }) {
  const { notify } = useApp();
  const [runId, setRunId] = useState('');
  const [values, setValues] = useState({});
  const [preview, setPreview] = useState(null);
  const [busy, setBusy] = useState(false);
  const run = reviewQueue.find((r) => r.id === runId) ?? reviewQueue[0];
  const doc = documents.find((d) => d.id === run?.documentId);
  const flaggedCount = (r) => Object.values(r.normalized?.validation ?? {}).filter((v) => v.status === 'REVIEW').length;
  const failed = run?.status === 'FAILED';
  const reason = (r) => (r.status === 'FAILED' ? failureOf(r).label : `${flaggedCount(r)} to check`);
  const failure = failed ? failureOf(run) : null;

  useEffect(() => {
    if (!run) { setValues({}); return; }
    const start = {};
    for (const f of project.fields) start[f.name] = show(run.normalized?.data?.[f.name]);
    setValues(start);
  }, [run?.id]);

  useEffect(() => {
    let url;
    setPreview(null);
    if (!run) return undefined;
    api.blob(`/documents/${run.documentId}/content`).then((b) => { url = URL.createObjectURL(b); setPreview({ url, type: b.type }); })
      .catch((e) => notify('error', 'Cannot load document', e.message));
    return () => url && URL.revokeObjectURL(url);
  }, [run?.documentId]);
  const fileName = run?.documentName ?? doc?.fileName ?? '';

  const decide = async (saveAsTestCase) => {
    setBusy(true);
    try {
      await api.post(`/runs/${run.id}/review`, { values, saveAsTestCase });
      notify('success', saveAsTestCase ? 'Saved as test case' : 'Marked as reviewed', fileName);
      setRunId('');
      await Promise.all([reloadReview(), reload()]);
    } catch (e) { notify('error', 'Cannot save the review', e.message); }
    setBusy(false);
  };

  if (!run) {
    return (
      <section className="lh-card">
        <Stack gap={3}>
          <h3 className="lh-h3">Nothing to review</h3>
          <p className="lh-muted">
            An extraction lands here when a value needs a person: the model was less than {Math.round(project.confidenceThreshold * 100)}% sure, its quote
            is not in the document, the value breaks the field's pattern or allowed values, a required field is empty, or the extraction failed (unreadable file, a scan for the text engine, a model error). Extract a document in
            "Extract data" to fill the queue.
          </p>
        </Stack>
      </section>
    );
  }

  return (
    <Grid condensed className="lh-grid">
      <Column lg={8} md={8} sm={4}>
        <section className="lh-card">
          <Stack gap={5}>
            <div className="lh-row">
              <div>
                <h3 className="lh-h3">Review extraction</h3>
                <p className="lh-muted">{reviewQueue.length} waiting. Check each flagged value against the document and correct it.</p>
              </div>
            </div>
            <Select id="rv-run" labelText="Document" value={run.id} onChange={(e) => setRunId(e.target.value)}>
              {reviewQueue.map((r) => (
                <SelectItem key={r.id} value={r.id}
                  text={`${r.documentName ?? documents.find((d) => d.id === r.documentId)?.fileName ?? r.documentId}  (${reason(r)})`} />
              ))}
            </Select>
            {failed && (
              <InlineNotification kind="error" lowContrast hideCloseButton title={failure.title}
                subtitle={`${failure.hint} (${run.errorCode ?? 'error'}: ${run.error ?? 'no result from the connector'})`} />
            )}
            {project.fields.map((f) => {
              const verdict = run.normalized?.validation?.[f.name];
              const flagged = failed || verdict?.status === 'REVIEW';
              const options = f.allowedValues ?? [];
              return (
                <div key={f.name} className={`lh-field${flagged ? ' lh-flagged' : ''}`}>
                  {options.length > 0 ? (
                    <Select id={`rv-${f.name}`} size="sm" labelText={f.name} value={values[f.name] ?? ''}
                      onChange={(e) => setValues({ ...values, [f.name]: e.target.value })}>
                      <SelectItem value="" text="(no value)" />
                      {values[f.name] && !options.some((o) => o.toLowerCase() === values[f.name].toLowerCase())
                        && <SelectItem value={values[f.name]} text={`${values[f.name]}  (not allowed)`} />}
                      {options.map((o) => <SelectItem key={o} value={o} text={o} />)}
                    </Select>
                  ) : (
                    <TextInput id={`rv-${f.name}`} size="sm" labelText={`${f.name} (${f.type.toLowerCase()})`} value={values[f.name] ?? ''}
                      onChange={(e) => setValues({ ...values, [f.name]: e.target.value })} />
                  )}
                  <Evidence detail={run.details?.[f.name]} verdict={verdict} threshold={project.confidenceThreshold} />
                </div>
              );
            })}
            <InlineNotification kind="info" lowContrast hideCloseButton title="Test case"
              subtitle="Save as test case replaces this document's expected values with the values above. Blank means the document has no value." />
            <div className="lh-actions">
              <Button renderIcon={Save} disabled={busy} onClick={() => decide(true)}>Save as test case</Button>
              <Button kind="secondary" renderIcon={Checkmark} disabled={busy} onClick={() => decide(false)}>Mark as reviewed</Button>
              {doc?.expected && <Tag size="sm" type="cool-gray">this document already has a test case</Tag>}
            </div>
          </Stack>
        </section>
      </Column>
      <Column lg={8} md={8} sm={4}>
        <section className="lh-card">
          {failure && !failure.viewable ? (
            <div className="lh-unviewable">
              <h3 className="lh-card-title">This file cannot be displayed</h3>
              <p className="lh-muted">{fileName} is damaged ({run.errorCode}): no viewer can open it. The original bytes are kept, as received.</p>
              <Button kind="tertiary" size="sm" onClick={() => download(`/documents/${run.documentId}/content`, fileName)}>Download the original</Button>
            </div>
          ) : preview && (preview.type.startsWith('image/')
            ? <img className="lh-preview" src={preview.url} alt={fileName} />
            : <iframe className="lh-preview" src={preview.url} title={fileName} />)}
        </section>
      </Column>
    </Grid>
  );
}
