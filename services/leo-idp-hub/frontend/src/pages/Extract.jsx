import { useEffect, useState } from 'react';
import {
  Grid, Column, Tile, Stack, Button, TextInput, TextArea, Select, SelectItem, Toggle, Tag, InlineLoading,
  InlineNotification, Link,
} from '@carbon/react';
import { Add, TrashCan, Play, Save, Launch } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';

export const TYPES = ['STRING', 'NUMBER', 'DATE', 'BOOLEAN'];
const show = (v) => (v === null || v === undefined ? '' : String(v));

/** What the connector says about one value: where it is, the quote, whether the quote is real, how sure the model was. */
function Evidence({ detail, low, threshold }) {
  if (!detail || detail.value === null || detail.value === undefined) return null;
  const pct = detail.confidence == null ? null : Math.round(detail.confidence * 1000) / 10;
  return (
    <div className="lh-evidence">
      {pct !== null && <Tag size="sm" type={detail.confidence < threshold ? 'red' : 'green'}>{pct}% sure</Tag>}
      {detail.page && <Tag size="sm" type="cool-gray">page {detail.page}</Tag>}
      {detail.grounded === true && <Tag size="sm" type="green">quote found</Tag>}
      {detail.grounded === false && <Tag size="sm" type="red">quote not in document</Tag>}
      {detail.grounded === null && detail.quote && <Tag size="sm" type="gray">quote not checkable</Tag>}
      {low && <Tag size="sm" type="magenta">needs review</Tag>}
      {detail.quote && <blockquote className="lh-quote">{detail.quote}</blockquote>}
    </div>
  );
}

export default function Extract({ project, setProject, documents, reload }) {
  const { notify } = useApp();
  const [fields, setFields] = useState(project.fields);
  const [dirty, setDirty] = useState(false);
  const [docId, setDocId] = useState(documents[0]?.id ?? '');
  const [preview, setPreview] = useState(null);
  const [run, setRun] = useState(null);
  const [busy, setBusy] = useState(false);
  const [expected, setExpected] = useState({});
  const doc = documents.find((d) => d.id === docId);

  useEffect(() => { if (!docId && documents[0]) setDocId(documents[0].id); }, [documents, docId]);
  useEffect(() => {
    let url;
    setRun(null);
    setExpected(doc?.expected ?? {});
    if (!docId) return undefined;
    api.blob(`/documents/${docId}/content`).then((b) => { url = URL.createObjectURL(b); setPreview(url); })
      .catch((e) => notify('error', 'Cannot load document', e.message));
    return () => url && URL.revokeObjectURL(url);
  }, [docId]);

  const edit = (i, patch) => { setFields(fields.map((f, j) => (j === i ? { ...f, ...patch } : f))); setDirty(true); };
  const saveFields = async () => {
    try { const p = await api.put(`/projects/${project.id}/fields`, { fields }); setProject(p); setFields(p.fields); setDirty(false); notify('success', 'Fields saved'); return true; }
    catch (e) { notify('error', 'Cannot save fields', e.message); return false; }
  };
  const extract = async () => {
    if (dirty && !(await saveFields())) return;
    setBusy(true);
    try {
      const r = await api.post(`/projects/${project.id}/documents/${docId}/extract`);
      setRun(r);
      if (r.status === 'FAILED') notify('error', 'Extraction failed', r.error);
      else if (!doc?.expected) setExpected(r.normalized.data);
    } catch (e) { notify('error', 'Extraction failed', e.message); }
    setBusy(false);
  };
  const saveTestCase = async () => {
    try { await api.put(`/documents/${docId}/test-case`, expected); notify('success', 'Saved as test case', doc.fileName); reload(); }
    catch (e) { notify('error', 'Cannot save test case', e.message); }
  };
  const data = run?.normalized?.data ?? {};
  const missing = run?.normalized?.missingRequired ?? [];

  return (
    <Grid condensed className="lh-grid">
      <Column lg={8} md={8} sm={4}>
        <Tile className="lh-tile">
          <Stack gap={5}>
            <div className="lh-row"><h3 className="lh-h3">Extraction fields</h3>
              <div className="lh-actions">
                <Button kind="ghost" size="sm" renderIcon={Add} onClick={() => { setFields([...fields, { name: '', type: 'STRING', prompt: '', required: false }]); setDirty(true); }}>Add field</Button>
                <Button size="sm" renderIcon={Save} disabled={!dirty} onClick={saveFields}>Save fields</Button>
              </div>
            </div>
            {fields.length === 0 && <p className="lh-muted">No fields yet. A field is a name the process will use, a type, and a prompt that tells the model what to look for.</p>}
            {fields.map((f, i) => (
              <div key={i} className="lh-field">
                <div className="lh-field-top">
                  <TextInput id={`fn-${i}`} size="sm" labelText="Field name" value={f.name} placeholder="invoiceNumber"
                    invalid={!!f.name && !/^[A-Za-z_][A-Za-z0-9_]*$/.test(f.name)} invalidText="Letters, digits and _ only"
                    onChange={(e) => edit(i, { name: e.target.value })} />
                  <Select id={`ft-${i}`} size="sm" labelText="Type" value={f.type} onChange={(e) => edit(i, { type: e.target.value })}>
                    {TYPES.map((t) => <SelectItem key={t} value={t} text={t.toLowerCase()} />)}
                  </Select>
                  <Toggle id={`fr-${i}`} size="sm" labelText="Required" labelA="" labelB="" toggled={f.required} onToggle={(v) => edit(i, { required: v })} />
                  <Button kind="ghost" size="sm" hasIconOnly iconDescription="Delete field" renderIcon={TrashCan}
                    onClick={() => { setFields(fields.filter((_, j) => j !== i)); setDirty(true); }} />
                </div>
                <TextArea id={`fp-${i}`} labelText="Prompt" rows={2} value={f.prompt} placeholder="Describe what to extract"
                  onChange={(e) => edit(i, { prompt: e.target.value })} />
                {run && (
                  <div className="lh-result">
                    <span className="lh-muted">Extracted:</span>
                    <code className={data[f.name] === null || data[f.name] === undefined ? 'lh-null' : ''}>{show(data[f.name]) || 'null'}</code>
                    {missing.includes(f.name) && <Tag size="sm" type="red">required, missing</Tag>}
                    <TextInput id={`fe-${i}`} size="sm" labelText="Expected" hideLabel placeholder="Expected value"
                      value={show(expected[f.name])} onChange={(e) => setExpected({ ...expected, [f.name]: e.target.value })} />
                  </div>
                )}
                {run && (
                  <Evidence detail={run.details?.[f.name]} low={(run.normalized?.lowConfidence ?? []).includes(f.name)}
                    threshold={project.confidenceThreshold} />
                )}
              </div>
            ))}
          </Stack>
        </Tile>
      </Column>
      <Column lg={8} md={8} sm={4}>
        <Tile className="lh-tile">
          <Stack gap={5}>
            <Select id="doc" labelText="Test document" value={docId} onChange={(e) => setDocId(e.target.value)}>
              {documents.length === 0 && <SelectItem value="" text="Upload a document first" />}
              {documents.map((d) => <SelectItem key={d.id} value={d.id} text={d.fileName + (d.expected ? '  (test case)' : '')} />)}
            </Select>
            <div className="lh-actions">
              <Button renderIcon={Play} disabled={!docId || busy || fields.length === 0} onClick={extract}>
                {busy ? 'Extracting...' : 'Extract document'}
              </Button>
              <Button kind="secondary" renderIcon={Save} disabled={!run || run.status !== 'COMPLETED'} onClick={saveTestCase}>Save as test case</Button>
            </div>
            {busy && <InlineLoading description={`Running ${project.modelId} through the cluster's IDP connector...`} />}
            {run && run.status === 'COMPLETED' && (run.normalized?.lowConfidence ?? []).length > 0 && (
              <InlineNotification kind="warning" lowContrast hideCloseButton title="A person should check"
                subtitle={`${run.normalized.lowConfidence.join(', ')}: below ${Math.round(project.confidenceThreshold * 100)}% sure or the quote is not in the document. A process built from this template sends it to "Review extraction".`} />
            )}
            {run && run.status === 'COMPLETED' && (
              <>
                <InlineNotification kind="success" lowContrast hideCloseButton title="Extracted"
                  subtitle={`${run.totalTokens ?? '?'} tokens, ${(run.latencyMs / 1000).toFixed(1)} s`} />
                {/* a link inside InlineNotification makes Carbon throw, so it sits next to it */}
                <Link href={run.operateUrl} target="_blank" renderIcon={Launch}>Instance in Operate</Link>
              </>
            )}
            {run && run.status === 'FAILED' && (
              <InlineNotification kind="error" lowContrast hideCloseButton title="Extraction failed" subtitle={run.error} />
            )}
            {preview && doc && (doc.contentType.startsWith('image/')
              ? <img className="lh-preview" src={preview} alt={doc.fileName} />
              : <iframe className="lh-preview" src={preview} title={doc.fileName} />)}
          </Stack>
        </Tile>
      </Column>
    </Grid>
  );
}
