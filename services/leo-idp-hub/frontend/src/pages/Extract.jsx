import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  Stack, Button, TextInput, TextArea, Select, SelectItem, Toggle, Tag, InlineLoading, InlineNotification, Link,
} from '@carbon/react';
import { TrashCan, Launch } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import ModelBar from './ModelBar.jsx';

export const TYPES = ['STRING', 'NUMBER', 'DATE', 'BOOLEAN'];
export const show = (v) => (v === null || v === undefined ? '' : String(v));

const FIELD_NAME = /^[A-Za-z_][A-Za-z0-9_]*$/;
const validRegex = (p) => { if (!p) return true; try { new RegExp(p); return true; } catch { return false; } };
const validField = (f) => FIELD_NAME.test(f.name) && f.prompt.trim() !== '' && validRegex(f.pattern);
const same = (a, b) => show(a).trim().toLowerCase() === show(b).trim().toLowerCase();

/** The form keeps allowed values as one comma separated text; the API wants a list. */
export const toForm = (fields) => fields.map((f) => ({ ...f, pattern: f.pattern ?? '', allowedText: (f.allowedValues ?? []).join(', ') }));
export const fromForm = (fields) => fields.map(({ allowedText, ...f }) => ({
  ...f,
  pattern: f.type === 'STRING' && f.pattern ? f.pattern : null,
  allowedValues: f.type === 'STRING' ? (allowedText ?? '').split(',').map((x) => x.trim()).filter(Boolean) : [],
}));

/** Why a value is flagged, in words a reviewer reads. */
export const REASONS = {
  REQUIRED_MISSING: 'required, but no value',
  LOW_CONFIDENCE: 'model was unsure',
  QUOTE_NOT_FOUND: 'quote not in the document',
  PATTERN_MISMATCH: "doesn't match the pattern",
  NOT_ALLOWED_VALUE: 'not an allowed value',
};

/** One field's verdict: OK, no value, or needs review with every reason. */
export function Verdict({ verdict }) {
  if (!verdict) return null;
  if (verdict.status === 'OK') return <Tag size="sm" type="green">OK</Tag>;
  if (verdict.status === 'EMPTY') return <Tag size="sm" type="cool-gray">no value</Tag>;
  return (
    <>
      <Tag size="sm" type="magenta">needs review</Tag>
      {verdict.reasons.map((r) => <Tag key={r} size="sm" type="red">{REASONS[r] ?? r}</Tag>)}
    </>
  );
}

/** What the connector says about one value: where it is, the quote, whether the quote is real, how sure the model was. */
export function Evidence({ detail, verdict, threshold }) {
  const hasValue = detail && detail.value !== null && detail.value !== undefined;
  if (!hasValue && !verdict) return null;
  const pct = !hasValue || detail.confidence == null ? null : Math.round(detail.confidence * 1000) / 10;
  return (
    <div className="lh-evidence">
      <Verdict verdict={verdict} />
      {pct !== null && <Tag size="sm" type={detail.confidence < threshold ? 'red' : 'green'}>{pct}% sure</Tag>}
      {hasValue && detail.page && <Tag size="sm" type="cool-gray">page {detail.page}</Tag>}
      {hasValue && detail.grounded === true && <Tag size="sm" type="green">quote found</Tag>}
      {hasValue && detail.grounded === null && detail.quote && <Tag size="sm" type="gray">quote not checkable</Tag>}
      {hasValue && detail.quote && <blockquote className="lh-quote">{detail.quote}</blockquote>}
    </div>
  );
}

/**
 * Same screen as Camunda Hub's "Extract data": a Model & extraction card (engine, model, Extract document,
 * Save as test case) and an Extraction fields card (add row, then one card per field with its prompt and the
 * extracted value). Fields save as you go, like Hub. Extra on top of Hub: type, required, allowed values and
 * pattern under "Type, required and rules", and the evidence tags under each value.
 */
export default function Extract({ project, setProject, documents, reload }) {
  const { notify } = useApp();
  const [fields, setFieldsState] = useState(toForm(project.fields));
  const fieldsRef = useRef(fields);
  const [unsaved, setUnsaved] = useState(false);
  const [draft, setDraft] = useState({ name: '', prompt: '' });
  const [params, setParams] = useSearchParams();
  const docId = documents.some((d) => d.id === params.get('doc')) ? params.get('doc') : (documents[0]?.id ?? '');
  const setDocId = (v) => setParams(v ? { doc: v } : {}, { replace: true });
  const [preview, setPreview] = useState(null);
  const [run, setRun] = useState(null);
  const [values, setValues] = useState({});
  const [busy, setBusy] = useState(false);
  const doc = documents.find((d) => d.id === docId);
  const expected = doc?.expected ?? {};

  const setFields = (next) => { fieldsRef.current = next; setFieldsState(next); };

  useEffect(() => {
    let url;
    setRun(null);
    setValues({});
    if (!docId) return undefined;
    api.blob(`/documents/${docId}/content`).then((b) => { url = URL.createObjectURL(b); setPreview(url); })
      .catch((e) => notify('error', 'Cannot load document', e.message));
    return () => url && URL.revokeObjectURL(url);
  }, [docId]);

  /** Saves the whole field list; a half-typed field (no prompt yet, bad name) waits until it is complete. */
  const persist = async (next = fieldsRef.current) => {
    if (!next.every(validField)) { setUnsaved(true); return false; }
    try {
      setProject(await api.put(`/projects/${project.id}/fields`, { fields: fromForm(next) }));
      setUnsaved(false);
      return true;
    } catch (e) { setUnsaved(true); notify('error', 'Cannot save fields', e.message); return false; }
  };
  const type = (i, patch) => setFields(fieldsRef.current.map((f, j) => (j === i ? { ...f, ...patch } : f)));
  const commit = (i, patch) => { const next = fieldsRef.current.map((f, j) => (j === i ? { ...f, ...patch } : f)); setFields(next); persist(next); };
  const add = async () => {
    const next = [...fieldsRef.current, { name: draft.name.trim(), prompt: draft.prompt.trim(), type: 'STRING', required: false, pattern: '', allowedText: '' }];
    setFields(next);
    if (await persist(next)) setDraft({ name: '', prompt: '' });
  };
  const remove = (i) => { const next = fieldsRef.current.filter((_, j) => j !== i); setFields(next); persist(next); };

  const extract = async () => {
    if (unsaved && !(await persist())) return;
    setBusy(true);
    try {
      const r = await api.post(`/projects/${project.id}/documents/${docId}/extract`);
      setRun(r);
      if (r.status === 'FAILED') notify('error', 'Extraction failed', r.error);
      else setValues(Object.fromEntries(project.fields.map((f) => [f.name, show(r.normalized?.data?.[f.name])])));
    } catch (e) { notify('error', 'Extraction failed', e.message); }
    setBusy(false);
  };
  const saveTestCase = async () => {
    const body = Object.fromEntries(project.fields.map((f) => [f.name, values[f.name]?.trim() ? values[f.name].trim() : null]));
    try { await api.put(`/documents/${docId}/test-case`, body); notify('success', 'Saved as test case', doc.fileName); reload(); }
    catch (e) { notify('error', 'Cannot save test case', e.message); }
  };
  const flagged = Object.entries(run?.normalized?.validation ?? {}).filter(([, v]) => v.status === 'REVIEW');
  const done = run?.status === 'COMPLETED';

  return (
    <div className="lh-extract">
      <div className="lh-extract-left">
        <section className="lh-card lh-fields-card">
          <div className="lh-row">
            <h3 className="lh-card-title">Extraction fields</h3>
            {unsaved && <Tag size="sm" type="warm-gray">not saved: a field needs a valid name and a prompt</Tag>}
          </div>
          <div className="lh-addrow">
            <TextInput id="add-name" labelText="Field name" placeholder="Field name" value={draft.name}
              invalid={!!draft.name && !FIELD_NAME.test(draft.name)} invalidText="Letters, digits and _ only"
              onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
            <TextInput id="add-prompt" labelText="Prompt" placeholder="Add prompt - describe the expected outcome" value={draft.prompt}
              onChange={(e) => setDraft({ ...draft, prompt: e.target.value })} />
            <Button kind="tertiary" disabled={!FIELD_NAME.test(draft.name) || !draft.prompt.trim()} onClick={add}>Add field</Button>
          </div>
          <div className="lh-fields-scroll">
            {fields.length === 0 && <p className="lh-muted">No fields yet. A field is a name the process will use and a prompt that tells the model what to look for.</p>}
            {fields.map((f, i) => {
              const exp = expected[f.name];
              const mismatch = done && exp !== undefined && exp !== null && !same(values[f.name], exp);
              return (
                <div key={i} className="lh-hfield">
                  <div className="lh-hfield-grid">
                    <Stack gap={4}>
                      <TextInput id={`fn-${i}`} labelText="Field name" value={f.name} placeholder="invoiceNumber"
                        invalid={!!f.name && !FIELD_NAME.test(f.name)} invalidText="Letters, digits and _ only"
                        onChange={(e) => type(i, { name: e.target.value })} onBlur={() => persist()} />
                      <div className="lh-prompt">
                        <TextArea id={`fp-${i}`} labelText="Prompt" rows={2} value={f.prompt} placeholder="Describe what to extract"
                          onChange={(e) => type(i, { prompt: e.target.value })} onBlur={() => persist()} />
                      </div>
                    </Stack>
                    <TextArea id={`fv-${i}`} labelText="Extracted value" rows={5} value={values[f.name] ?? ''} disabled={!done}
                      invalid={mismatch} invalidText={`Doesn't match expected output: ${show(exp)}`}
                      helperText={!mismatch && exp !== undefined && exp !== null ? `Expected output: ${show(exp)}` : undefined}
                      onChange={(e) => setValues({ ...values, [f.name]: e.target.value })} />
                    <Button kind="ghost" size="sm" hasIconOnly iconDescription="Delete field" tooltipPosition="left" renderIcon={TrashCan} onClick={() => remove(i)} />
                  </div>
                  {done && <Evidence detail={run.details?.[f.name]} verdict={run.normalized?.validation?.[f.name]} threshold={project.confidenceThreshold} />}
                  <details className="lh-more">
                    <summary>Type, required and rules{f.required || f.pattern || f.allowedText ? ' (set)' : ''}</summary>
                    <div className="lh-field-top">
                      <Select id={`ft-${i}`} size="sm" labelText="Type" value={f.type} onChange={(e) => commit(i, { type: e.target.value })}>
                        {TYPES.map((t) => <SelectItem key={t} value={t} text={t.toLowerCase()} />)}
                      </Select>
                      <Toggle id={`fr-${i}`} size="sm" labelText="Required" labelA="" labelB="" toggled={f.required} onToggle={(v) => commit(i, { required: v })} />
                    </div>
                    {f.type === 'STRING' && (
                      <div className="lh-rules">
                        <TextInput id={`fa-${i}`} size="sm" labelText="Allowed values" value={f.allowedText ?? ''} placeholder="Paid, Unpaid (empty: any value)"
                          onChange={(e) => type(i, { allowedText: e.target.value })} onBlur={() => persist()} />
                        <TextInput id={`fx-${i}`} size="sm" labelText="Pattern (regular expression)" value={f.pattern ?? ''} placeholder="^INV-[0-9]+$"
                          invalid={!validRegex(f.pattern)} invalidText="Not a valid regular expression"
                          onChange={(e) => type(i, { pattern: e.target.value })} onBlur={() => persist()} />
                      </div>
                    )}
                  </details>
                </div>
              );
            })}
          </div>
        </section>

        <section className="lh-card">
          <h3 className="lh-card-title">Model &amp; extraction</h3>
          <div className="lh-mx">
            <div className="lh-mx-selects">
              <ModelBar project={project} setProject={setProject} />
            </div>
            <div className="lh-mx-actions">
              <Button disabled={!docId || busy || fields.length === 0} onClick={extract}>{busy ? 'Extracting...' : 'Extract document'}</Button>
              <Button kind="tertiary" disabled={!done} onClick={saveTestCase}>Save as test case</Button>
            </div>
          </div>
          {(busy || run) && (
            <div className="lh-mx-note">
              {busy && <InlineLoading description={`Running ${project.modelId} through the cluster's IDP connector...`} />}
              {done && flagged.length > 0 && (
                <InlineNotification kind="warning" lowContrast hideCloseButton title="A person should check"
                  subtitle={`${flagged.map(([n]) => n).join(', ')}: a process built from this template sends it to "Review extraction"; here it waits in the Review tab.`} />
              )}
              {done && (
                <div>
                  <span className="lh-muted">{run.totalTokens ?? '?'} tokens, {(run.latencyMs / 1000).toFixed(1)} s · </span>
                  {/* a link inside InlineNotification makes Carbon throw, so it sits next to it */}
                  <Link href={run.operateUrl} target="_blank" renderIcon={Launch} size="sm">Instance in Operate</Link>
                </div>
              )}
              {run?.status === 'FAILED' && <InlineNotification kind="error" lowContrast hideCloseButton title="Extraction failed" subtitle={run.error} />}
            </div>
          )}
        </section>
      </div>

      <section className="lh-card lh-viewer">
        <div className="lh-viewer-bar">
          <Select id="doc" inline hideLabel labelText="Document" size="sm" value={docId} onChange={(e) => setDocId(e.target.value)}>
            {documents.length === 0 && <SelectItem value="" text="Upload a document first" />}
            {documents.map((d) => <SelectItem key={d.id} value={d.id} text={d.fileName + (d.expected ? '  (test case)' : '')} />)}
          </Select>
          <span className="lh-spacer" />
          {doc && <span className="lh-muted">{doc.contentType}</span>}
        </div>
        <div className="lh-viewer-body">
          {preview && doc ? (doc.contentType.startsWith('image/')
            ? <img src={preview} alt={doc.fileName} />
            : <iframe src={`${preview}#toolbar=0&navpanes=0&view=FitH`} title={doc.fileName} />)
            : <div className="lh-viewer-empty">The document shows here.</div>}
        </div>
      </section>
    </div>
  );
}
