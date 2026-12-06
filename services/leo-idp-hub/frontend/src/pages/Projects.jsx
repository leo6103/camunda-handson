import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Button, Modal, TextInput, TextArea, Select, SelectItem, Stack, Table, TableHead, TableRow, TableHeader,
  TableBody, TableCell, TableContainer, Search,
} from '@carbon/react';
import { Add, DocumentView } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';

export const ENGINE_LABEL = { pdfBox: 'Fast extract', multimodal: 'Multimodal' };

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
      navigate(`/projects/${p.id}`);
    } catch (e) { notify('error', 'Cannot create project', e.message); }
  };

  const shown = (projects ?? []).filter((p) => p.name.toLowerCase().includes(q.toLowerCase()));
  const when = (t) => {
    const d = new Date(t);
    const today = new Date();
    if (d.toDateString() === today.toDateString()) return 'Today';
    if (d.toDateString() === new Date(today - 864e5).toDateString()) return 'Yesterday';
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' });
  };
  return (
    <div>
      <div className="lh-page-head">
        <h1 className="lh-h1" style={{ margin: 0 }}>IDP projects</h1>
        <Button renderIcon={Add} onClick={() => setOpen(true)}>Create IDP project</Button>
      </div>
      <div className="lh-search-row">
        <Search id="p-search" size="lg" labelText="Search IDP projects" placeholder="Search IDP projects..." value={q}
          onChange={(e) => setQ(e.target.value)} />
      </div>
      <TableContainer>
        <Table size="lg">
          <TableHead><TableRow>
            <TableHeader>Name</TableHeader><TableHeader style={{ width: '16rem' }}>Last modified</TableHeader>
            <TableHeader style={{ width: '16rem' }}>Created by</TableHeader>
          </TableRow></TableHead>
          <TableBody>
            {projects && shown.length === 0 && <TableRow><TableCell colSpan={3}>{q ? 'No IDP project matches.' : 'No IDP projects yet.'}</TableCell></TableRow>}
            {shown.map((p) => (
              <TableRow key={p.id} className="lh-click" onClick={() => navigate(`/projects/${p.id}`)}>
                <TableCell>
                  <span className="lh-name"><DocumentView size={18} />
                    <span>{p.name}<div className="lh-sub">Unstructured extraction · {p.modelId} · {p.fields.length} field{p.fields.length === 1 ? '' : 's'}</div></span>
                  </span>
                </TableCell>
                <TableCell>{when(p.updatedAt)}</TableCell>
                <TableCell>{p.createdBy}</TableCell>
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
    </div>
  );
}
