import { useEffect, useState } from 'react';
import {
  Grid, Column, Stack, Button, TextInput, Select, SelectItem, Tag, InlineNotification,
} from '@carbon/react';
import { Checkmark, Save } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import { Evidence, show } from './Extract.jsx';

/**
 * The review queue: extractions with a flagged value (unsure, quote not in the document, breaks a field's
 * rules, required but empty). A person fixes the values next to the document; the values they settle on can
 * become the document's test case in one click. Not in Camunda Hub.
 */
export default function Review({ project, documents, reload, reviewQueue, reloadReview }) {
  const { notify } = useApp();
  const [runId, setRunId] = useState('');
  const [values, setValues] = useState({});
  const [preview, setPreview] = useState(null);
  const [busy, setBusy] = useState(false);
  const run = reviewQueue.find((r) => r.id === runId) ?? reviewQueue[0];
  const doc = documents.find((d) => d.id === run?.documentId);
  const flaggedCount = (r) => Object.values(r.normalized?.validation ?? {}).filter((v) => v.status === 'REVIEW').length;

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
    api.blob(`/documents/${run.documentId}/content`).then((b) => { url = URL.createObjectURL(b); setPreview(url); })
      .catch((e) => notify('error', 'Cannot load document', e.message));
    return () => url && URL.revokeObjectURL(url);
  }, [run?.documentId]);

  const decide = async (saveAsTestCase) => {
    setBusy(true);
    try {
      await api.post(`/runs/${run.id}/review`, { values, saveAsTestCase });
      notify('success', saveAsTestCase ? 'Saved as test case' : 'Marked as reviewed', doc?.fileName);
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
            is not in the document, the value breaks the field's pattern or allowed values, or a required field is empty. Extract a document in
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
                  text={`${documents.find((d) => d.id === r.documentId)?.fileName ?? r.documentId}  (${flaggedCount(r)} to check)`} />
              ))}
            </Select>
            {project.fields.map((f) => {
              const verdict = run.normalized?.validation?.[f.name];
              const flagged = verdict?.status === 'REVIEW';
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
          {preview && doc && (doc.contentType.startsWith('image/')
            ? <img className="lh-preview" src={preview} alt={doc.fileName} />
            : <iframe className="lh-preview" src={preview} title={doc.fileName} />)}
        </section>
      </Column>
    </Grid>
  );
}
