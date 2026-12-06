import { useCallback, useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import {
  Breadcrumb, BreadcrumbItem, Tabs, TabList, Tab, TabPanels, TabPanel, Tag, Stack, Button, TextInput, TextArea,
  Select, SelectItem, FileUploaderDropContainer, Table, TableHead, TableRow, TableHeader, TableBody, TableCell,
  TableContainer, InlineLoading,
} from '@carbon/react';
import { TrashCan, DocumentPdf, Image } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import { ENGINE_LABEL } from './Projects.jsx';
import Extract from './Extract.jsx';
import Validate from './Validate.jsx';
import Review from './Review.jsx';
import Publish from './Publish.jsx';
import Runs from './Runs.jsx';

const TABS = ['documents', 'extract', 'validate', 'review', 'publish', 'runs', 'settings'];

export default function ProjectPage() {
  const { id, tab = 'extract' } = useParams();
  const { notify } = useApp();
  const navigate = useNavigate();
  const [project, setProject] = useState(null);
  const [documents, setDocuments] = useState([]);
  const [validation, setValidation] = useState(null);
  const [comparison, setComparison] = useState(null);
  const [reviewQueue, setReviewQueue] = useState([]);

  const load = useCallback(async () => {
    try {
      const [p, d, q, v] = await Promise.all([api.get(`/projects/${id}`), api.get(`/projects/${id}/documents`), api.get(`/projects/${id}/review`), api.get(`/projects/${id}/validation`)]);
      setProject(p);
      setDocuments(d);
      setReviewQueue(q);
      setValidation((cur) => cur ?? v.validation ?? null);
      setComparison((cur) => cur ?? (v.comparison?.length ? v.comparison : null));
    } catch (e) { notify('error', 'Cannot load project', e.message); }
  }, [id, notify]);
  useEffect(() => { load(); }, [load]);

  if (!project) return <InlineLoading description="Loading project..." />;
  const index = Math.max(0, TABS.indexOf(tab));
  const ctx = { project, setProject, documents, reload: load, validation, setValidation, comparison, setComparison, reviewQueue, reloadReview: load };

  return (
    <Stack gap={5}>
      <Breadcrumb noTrailingSlash>
        <BreadcrumbItem href="/" onClick={(e) => { e.preventDefault(); navigate('/'); }}>IDP projects</BreadcrumbItem>
        <BreadcrumbItem isCurrentPage>{project.name}</BreadcrumbItem>
      </Breadcrumb>
      <div className="lh-title">
        <div>
          <h1 className="lh-h1">{project.name}</h1>
          {project.description && <p className="lh-muted">{project.description}</p>}
          <div className="lh-tags">
            <Tag type="blue">unstructured extraction</Tag>
            <Tag type="cool-gray">{project.modelId}</Tag>
            <Tag type="teal">{ENGINE_LABEL[project.extractorType]}</Tag>
            <Tag type="magenta">review below {Math.round(project.confidenceThreshold * 100)}%</Tag>
            <Tag type="purple">{project.fields.length} fields</Tag>
            <Tag type="green">{documents.filter((d) => d.expected).length} test cases</Tag>
          </div>
        </div>
      </div>
      <Tabs selectedIndex={index} onChange={({ selectedIndex }) => navigate(`/projects/${id}/${TABS[selectedIndex]}`)}>
        <TabList aria-label="IDP project sections" contained>
          <Tab>Upload documents</Tab><Tab>Extract data</Tab><Tab>Validate extraction</Tab>
          <Tab>Review{reviewQueue.length > 0 && <Tag size="sm" type="magenta" className="lh-tab-count">{reviewQueue.length}</Tag>}</Tab>
          <Tab>Publish &amp; use</Tab><Tab>Runs</Tab><Tab>Settings</Tab>
        </TabList>
        <TabPanels>
          <TabPanel>{index === 0 && <Documents {...ctx} />}</TabPanel>
          <TabPanel>{index === 1 && <Extract {...ctx} />}</TabPanel>
          <TabPanel>{index === 2 && <Validate {...ctx} />}</TabPanel>
          <TabPanel>{index === 3 && <Review {...ctx} />}</TabPanel>
          <TabPanel>{index === 4 && <Publish {...ctx} />}</TabPanel>
          <TabPanel>{index === 5 && <Runs {...ctx} />}</TabPanel>
          <TabPanel>{index === 6 && <Settings {...ctx} />}</TabPanel>
        </TabPanels>
      </Tabs>
    </Stack>
  );
}

function Documents({ project, documents, reload }) {
  const { notify } = useApp();
  const [busy, setBusy] = useState(false);
  const upload = async (files) => {
    setBusy(true);
    for (const f of files) {
      try { await api.upload(`/projects/${project.id}/documents`, f); notify('success', 'Uploaded', f.name); }
      catch (e) { notify('error', `Cannot upload ${f.name}`, e.message); }
    }
    setBusy(false);
    reload();
  };
  const remove = async (d) => {
    try { await api.del(`/documents/${d.id}`); reload(); } catch (e) { notify('error', 'Cannot delete', e.message); }
  };
  return (
    <Stack gap={6}>
      <FileUploaderDropContainer labelText="Drag PDF or image files here, or click to upload (max 10 MB each)"
        accept={['.pdf', '.png', '.jpg', '.jpeg']} multiple disabled={busy}
        onAddFiles={(e, { addedFiles }) => upload(addedFiles)} />
      {busy && <InlineLoading description="Uploading..." />}
      <TableContainer title="Documents" description="Sample documents to design and validate the extraction.">
        <Table size="md">
          <TableHead><TableRow>
            <TableHeader>Document name</TableHeader><TableHeader>Type</TableHeader><TableHeader>Size</TableHeader>
            <TableHeader>Test case</TableHeader><TableHeader>Uploaded</TableHeader><TableHeader />
          </TableRow></TableHead>
          <TableBody>
            {documents.length === 0 && <TableRow><TableCell colSpan={6}>No documents yet.</TableCell></TableRow>}
            {documents.map((d) => (
              <TableRow key={d.id}>
                <TableCell><span className="lh-name">{d.contentType.startsWith('image/') ? <Image /> : <DocumentPdf />} {d.fileName}</span></TableCell>
                <TableCell>{d.contentType}</TableCell>
                <TableCell>{(d.sizeBytes / 1024).toFixed(1)} KB</TableCell>
                <TableCell>{d.expected ? <Tag type="green" size="sm">expected values saved</Tag> : <Tag type="cool-gray" size="sm">none</Tag>}</TableCell>
                <TableCell>{new Date(d.uploadedAt).toLocaleString()} by {d.uploadedBy}</TableCell>
                <TableCell><Button kind="ghost" size="sm" hasIconOnly iconDescription="Delete" renderIcon={TrashCan} onClick={() => remove(d)} /></TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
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
