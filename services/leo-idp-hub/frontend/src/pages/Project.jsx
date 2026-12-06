import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import {
  Stack, Button, TextInput, TextArea, Select, SelectItem, Table, TableHead, TableRow, TableHeader, TableBody, TableCell,
  TableContainer, InlineLoading, Search, OverflowMenu, OverflowMenuItem, MenuButton, MenuItem,
} from '@carbon/react';
import { TrashCan, View } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import { ENGINE_LABEL } from './Projects.jsx';
import Extract from './Extract.jsx';
import Validate from './Validate.jsx';
import Review from './Review.jsx';
import Publish from './Publish.jsx';
import Runs from './Runs.jsx';

/** Camunda Hub's three tabs, then ours (Review, Runs). Versions and Settings open from the buttons on the right, as in Hub. */
const PILLS = [
  ['documents', 'Upload documents'], ['extract', 'Extract data'], ['validate', 'Validate extraction'],
  ['review', 'Review'], ['runs', 'Runs'],
];
const ALIASES = { upload: 'documents', publish: 'versions' };

export default function ProjectPage() {
  const { id, tab: rawTab = 'documents' } = useParams();
  const tab = ALIASES[rawTab] ?? rawTab;
  const { notify, setCrumb } = useApp();
  const navigate = useNavigate();
  const [project, setProject] = useState(null);
  const [documents, setDocuments] = useState([]);
  const [validation, setValidation] = useState(null);
  const [comparison, setComparison] = useState(null);
  const [reviewQueue, setReviewQueue] = useState([]);
  const [versionsKey, setVersionsKey] = useState(0);
  const [publishing, setPublishing] = useState(false);
  const [missing, setMissing] = useState(false);

  const load = useCallback(async () => {
    try {
      const [p, d, q, v] = await Promise.all([api.get(`/projects/${id}`), api.get(`/projects/${id}/documents`), api.get(`/projects/${id}/review`), api.get(`/projects/${id}/validation`)]);
      setProject(p);
      setDocuments(d);
      setReviewQueue(q);
      setValidation((cur) => cur ?? v.validation ?? null);
      setComparison((cur) => cur ?? (v.comparison?.length ? v.comparison : null));
    } catch (e) {
      // a deleted project (an old link or tab) is not an error to report, just say so
      if (/not found|404/i.test(e.message)) setMissing(true);
      else notify('error', 'Cannot load project', e.message);
    }
  }, [id, notify]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => { setCrumb(project?.name ?? null); return () => setCrumb(null); }, [project?.name, setCrumb]);

  if (missing) {
    return (
      <div className="lh-page-head" style={{ flexDirection: 'column', alignItems: 'flex-start', gap: '.75rem' }}>
        <h1 className="lh-h1" style={{ margin: 0 }}>Project not found</h1>
        <p className="lh-muted">This IDP project does not exist any more (it was deleted, or the link is old).</p>
        <Button kind="tertiary" onClick={() => navigate('/')}>Back to IDP projects</Button>
      </div>
    );
  }
  if (!project) return <InlineLoading description="Loading project..." />;
  const go = (t, query = '') => navigate(`/projects/${id}/${t}${query}`);
  const ctx = { project, setProject, documents, reload: load, validation, setValidation, comparison, setComparison, reviewQueue, reloadReview: load, go };

  /**
   * Hub's Publish menu. Both freeze the project as a template version and put it into Camunda Hub: to the workspace
   * (a version of the file in the Hub project) or to the organization (shared resources, "Choose element template").
   */
  const publish = async (scope) => {
    setPublishing(true);
    try {
      const v = await api.post(`/projects/${project.id}/versions`, { accuracy: validation?.accuracy ?? null, scope });
      if (v.hubVersionKey) notify('success', `Published version ${v.version} to ${scope === 'WORKSPACE' ? 'the workspace' : 'the organization'}`,
        scope === 'WORKSPACE' ? 'A version of the template in the Camunda Hub project.' : 'Shared resources in Camunda Hub: listed in "Choose element template".');
      else if (v.hubError) notify('warning', `Published version ${v.version}, but not to Camunda Hub`, v.hubError);
      else notify('success', `Published version ${v.version}`, v.templateId);
      setVersionsKey((k) => k + 1);
      go('versions');
    } catch (e) { notify('error', 'Cannot publish', e.message); }
    setPublishing(false);
  };

  return (
    <div>
      <div className="lh-bar">
        <nav className="lh-pills" aria-label="IDP project sections">
          {PILLS.map(([key, label]) => (
            <button key={key} type="button" className={tab === key ? 'on' : ''} aria-current={tab === key ? 'page' : undefined} onClick={() => go(key)}>
              {label}{key === 'review' && reviewQueue.length > 0 && <span className="lh-count">{reviewQueue.length}</span>}
            </button>
          ))}
        </nav>
        <div className="lh-bar-right">
          <Button kind={tab === 'versions' ? 'secondary' : 'ghost'} onClick={() => go('versions')}>Versions</Button>
          <MenuButton label={publishing ? 'Publishing...' : 'Publish'} kind="primary" size="md" menuAlignment="bottom-end"
            disabled={publishing || project.fields.length === 0}>
            <MenuItem label="Publish to workspace" onClick={() => publish('WORKSPACE')} />
            <MenuItem label="Publish to organization" onClick={() => publish('ORGANIZATION')} />
          </MenuButton>
          <OverflowMenu aria-label="More" iconDescription="More" flipped size="md">
            <OverflowMenuItem itemText="Settings" onClick={() => go('settings')} />
          </OverflowMenu>
        </div>
      </div>
      {tab === 'documents' && <Documents {...ctx} />}
      {tab === 'extract' && <Extract {...ctx} />}
      {tab === 'validate' && <Validate {...ctx} />}
      {tab === 'review' && <Review {...ctx} />}
      {tab === 'runs' && <Runs {...ctx} />}
      {tab === 'versions' && <Publish key={versionsKey} {...ctx} />}
      {tab === 'settings' && <Settings {...ctx} />}
    </div>
  );
}

/** Camunda Hub's Upload documents tab: search, an Upload documents button, the documents with Extract and delete on hover. */
function Documents({ project, documents, reload, go }) {
  const { notify } = useApp();
  const [busy, setBusy] = useState(false);
  const [q, setQ] = useState('');
  const input = useRef(null);
  const upload = async (files) => {
    setBusy(true);
    for (const f of files) {
      try { await api.upload(`/projects/${project.id}/documents`, f); }
      catch (e) { notify('error', `Cannot upload ${f.name}`, e.message); }
    }
    setBusy(false);
    reload();
  };
  const remove = async (d) => {
    if (!window.confirm(`Delete ${d.fileName}${d.expected ? ' and its test case' : ''}?`)) return;
    try { await api.del(`/documents/${d.id}`); reload(); } catch (e) { notify('error', 'Cannot delete', e.message); }
  };
  const shown = documents.filter((d) => d.fileName.toLowerCase().includes(q.toLowerCase()));
  return (
    <div>
      <div className="lh-toolbar">
        <Search id="doc-search" size="lg" className="lh-search" labelText="Search document" placeholder="Search document" value={q}
          onChange={(e) => setQ(e.target.value)} />
        <div className="lh-actions">
          {busy && <InlineLoading description="Uploading..." />}
          <input ref={input} type="file" accept=".pdf,.png,.jpg,.jpeg" multiple hidden
            onChange={(e) => { upload([...e.target.files]); e.target.value = ''; }} />
          <Button kind="tertiary" disabled={busy} onClick={() => input.current.click()}>Upload documents</Button>
        </div>
      </div>
      <TableContainer>
        <Table size="lg">
          <TableHead><TableRow><TableHeader>Document name</TableHeader><TableHeader /></TableRow></TableHead>
          <TableBody>
            {shown.length === 0 && <TableRow><TableCell colSpan={2}>{q ? 'No document matches.' : 'No documents yet. Upload PDF or image files (max 10 MB each).'}</TableCell></TableRow>}
            {shown.map((d) => (
              <TableRow key={d.id}>
                <TableCell>{d.fileName}{d.expected && <span className="lh-badge" title="Expected values saved">test case</span>}</TableCell>
                <TableCell>
                  <div className="lh-row-actions">
                    <Button kind="ghost" size="sm" renderIcon={View} onClick={() => go('extract', `?doc=${d.id}`)}>Extract</Button>
                    <Button kind="ghost" size="sm" hasIconOnly iconDescription="Delete" tooltipPosition="left" renderIcon={TrashCan} onClick={() => remove(d)} />
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </div>
  );
}

function Settings({ project, setProject }) {
  const { me, notify } = useApp();
  const navigate = useNavigate();
  const [form, setForm] = useState({ name: project.name, description: project.description ?? '', modelId: project.modelId, extractorType: project.extractorType, confidenceThreshold: project.confidenceThreshold });
  const save = async () => {
    try { setProject(await api.put(`/projects/${project.id}`, form)); notify('success', 'Settings saved'); }
    catch (e) { notify('error', 'Cannot save', e.message); }
  };
  const remove = async () => {
    if (!window.confirm(`Delete "${project.name}" with its documents, runs and template versions?`)) return;
    try { await api.del(`/projects/${project.id}`); navigate('/'); } catch (e) { notify('error', 'Cannot delete', e.message); }
  };
  return (
    <Stack gap={6} className="lh-narrow">
      <h2 className="lh-h2">Settings</h2>
      <TextInput id="s-name" labelText="Name" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
      <TextArea id="s-desc" labelText="Description" rows={2} value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} />
      <Select id="s-model" labelText="Extraction model" value={form.modelId} onChange={(e) => setForm({ ...form, modelId: e.target.value })}>
        {(me?.models ?? []).map((m) => <SelectItem key={m} value={m} text={m} />)}
      </Select>
      <Select id="s-engine" labelText="Extraction engine" value={form.extractorType} onChange={(e) => setForm({ ...form, extractorType: e.target.value })}
        helperText="Provider: OpenAI-compatible (cluster connector secrets IDP_OPENAI_COMPATIBLE_*). The hub stores no API key.">
        {(me?.extractors ?? []).map((x) => <SelectItem key={x} value={x} text={ENGINE_LABEL[x] ?? x} />)}
      </Select>
      <TextInput id="s-threshold" labelText="Review threshold" type="number" min="0.05" max="1" step="0.05"
        value={form.confidenceThreshold} onChange={(e) => setForm({ ...form, confidenceThreshold: Number(e.target.value) })}
        helperText="A value the model was less sure of than this (lowest token probability inside the value) goes to a person in processes built from the template. 1 = review everything." />
      <div className="lh-actions">
        <Button onClick={save}>Save settings</Button>
        <Button kind="danger--tertiary" renderIcon={TrashCan} onClick={remove}>Delete project</Button>
      </div>
    </Stack>
  );
}
