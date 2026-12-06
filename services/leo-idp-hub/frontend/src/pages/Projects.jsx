import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Button, Modal, TextInput, TextArea, Select, SelectItem, Stack, Table, TableHead, TableRow, TableHeader,
  TableBody, TableCell, TableContainer, TableToolbar, TableToolbarContent, TableToolbarSearch, Tag,
} from '@carbon/react';
import { Add, DocumentView } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';

export const ENGINE_LABEL = { pdfBox: 'Fast extract (PDF text)', multimodal: 'Multimodal (model reads the file)' };

export default function Projects() {
  const { me, notify } = useApp();
  const [projects, setProjects] = useState(null);
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState('');
  const [form, setForm] = useState({ name: '', description: '', modelId: 'gpt-4.1', extractorType: 'pdfBox' });
  const navigate = useNavigate();

  const load = () => api.get('/projects').then(setProjects).catch((e) => notify('error', 'Cannot load projects', e.message));
  useEffect(() => { load(); }, []);

  const create = async () => {
    try {
      const p = await api.post('/projects', form);
      setOpen(false);
      navigate(`/projects/${p.id}/extract`);
    } catch (e) { notify('error', 'Cannot create project', e.message); }
  };

  const shown = (projects ?? []).filter((p) => p.name.toLowerCase().includes(q.toLowerCase()));
  return (
    <Stack gap={6}>
      <div>
        <h1 className="lh-h1">IDP projects</h1>
        <p className="lh-muted">Design extraction templates, test them through the cluster's IDP connector, publish them and build processes that use them.</p>
      </div>
      <TableContainer>
        <TableToolbar>
          <TableToolbarContent>
            <TableToolbarSearch persistent placeholder="Search IDP projects" onChange={(e) => setQ(e.target?.value ?? '')} />
            <Button renderIcon={Add} onClick={() => setOpen(true)}>Create IDP project</Button>
          </TableToolbarContent>
        </TableToolbar>
        <Table size="lg">
          <TableHead><TableRow>
            <TableHeader>Name</TableHeader><TableHeader>Model</TableHeader><TableHeader>Engine</TableHeader>
            <TableHeader>Fields</TableHeader><TableHeader>Created by</TableHeader><TableHeader>Last modified</TableHeader>
          </TableRow></TableHead>
          <TableBody>
            {projects && shown.length === 0 && <TableRow><TableCell colSpan={6}>No IDP projects yet.</TableCell></TableRow>}
            {shown.map((p) => (
              <TableRow key={p.id} className="lh-click" onClick={() => navigate(`/projects/${p.id}/extract`)}>
                <TableCell><span className="lh-name"><DocumentView /> {p.name}</span><div className="lh-muted">{p.description}</div></TableCell>
                <TableCell><Tag size="sm" type="cool-gray">{p.modelId}</Tag></TableCell>
                <TableCell>{ENGINE_LABEL[p.extractorType] ?? p.extractorType}</TableCell>
                <TableCell>{p.fields.length}</TableCell>
                <TableCell>{p.createdBy}</TableCell>
                <TableCell>{new Date(p.updatedAt).toLocaleString()}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>

      <Modal open={open} modalHeading="Create IDP project" primaryButtonText="Create" secondaryButtonText="Cancel"
        onRequestClose={() => setOpen(false)} onRequestSubmit={create} primaryButtonDisabled={!form.name.trim()}>
        <Stack gap={5}>
          <TextInput id="np-name" labelText="Name" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          <TextArea id="np-desc" labelText="Description (optional)" rows={2} value={form.description}
            onChange={(e) => setForm({ ...form, description: e.target.value })} />
          <Select id="np-model" labelText="Extraction model (OpenAI)" value={form.modelId} onChange={(e) => setForm({ ...form, modelId: e.target.value })}>
            {(me?.models ?? ['gpt-4.1']).map((m) => <SelectItem key={m} value={m} text={m} />)}
          </Select>
          <Select id="np-engine" labelText="Extraction engine" value={form.extractorType} onChange={(e) => setForm({ ...form, extractorType: e.target.value })}
            helperText="Provider: OpenAI-compatible endpoint configured on the cluster (connector secrets).">
            {(me?.extractors ?? ['pdfBox']).map((x) => <SelectItem key={x} value={x} text={ENGINE_LABEL[x] ?? x} />)}
          </Select>
        </Stack>
      </Modal>
    </Stack>
  );
}
