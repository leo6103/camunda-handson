import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Stack, Button, Tag, Modal, TextInput, Select, SelectItem, InlineLoading, Link, CodeSnippet,
  Table, TableHead, TableRow, TableHeader, TableBody, TableCell, TableContainer, TableToolbar, TableToolbarContent,
} from '@carbon/react';
import { Download, FlowConnection, Upload, Launch, Renew } from '@carbon/icons-react';
import { api, download } from '../api.js';
import { useApp } from '../App.jsx';

export default function Publish({ project }) {
  const { notify } = useApp();
  const [versions, setVersions] = useState([]);
  const [hub, setHub] = useState(null);
  const [syncing, setSyncing] = useState(null);
  const [processes, setProcesses] = useState([]);
  const [templateJson, setTemplateJson] = useState(null);
  const [modal, setModal] = useState(false);
  const [form, setForm] = useState({ versionId: '', processId: '', processName: '', layout: 'MINIMAL' });
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const [v, p] = await Promise.all([api.get(`/projects/${project.id}/versions`), api.get(`/projects/${project.id}/processes`)]);
      setVersions(v);
      setProcesses(p);
      api.get('/hub').then(setHub).catch(() => setHub(null));
      if (v[0]) setTemplateJson(await (await api.blob(`/versions/${v[0].id}/template`)).text());
    } catch (e) { notify('error', 'Cannot load versions', e.message); }
  }, [project.id, notify]);
  useEffect(() => { load(); }, [load]);

  const syncHub = async (v) => {
    setSyncing(v.id);
    try {
      await api.post(`/versions/${v.id}/hub`, {});
      notify('success', `v${v.version} is in Camunda Hub`, 'Open a process in Hub and choose the template.');
    } catch (e) { notify('error', 'Cannot publish to Camunda Hub', e.message); }
    setSyncing(null);
    load();
  };
  const openCreate = () => {
    const slug = project.name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/(^-|-$)/g, '');
    setForm({ versionId: versions[0]?.id ?? '', processId: `${slug}-intake`, processName: `${project.name} intake`, layout: 'MINIMAL' });
    setModal(true);
  };
  const createProcess = async () => {
    setBusy(true);
    try {
      const p = await api.post(`/versions/${form.versionId}/processes`, { processId: form.processId, processName: form.processName, layout: form.layout });
      notify('success', `Deployed ${p.processId} v${p.processVersion}`, `process definition ${p.processDefinitionKey}`);
      setModal(false);
      load();
    } catch (e) { notify('error', 'Cannot create process', e.message); }
    setBusy(false);
  };
  const versionOf = (id) => versions.find((v) => v.id === id);

  return (
    <Stack gap={6}>
      <div>
        <h2 className="lh-h2">Versions</h2>
        {hub && (hub.enabled
          ? <p className="lh-muted">{hub.error
            ? <>Camunda Hub is unreachable: {hub.error}</>
            : <>Publish creates a version of the element template ({project.fields.length} fields, {project.modelId}) in Camunda Hub, project <b>{hub.project}</b>. <i>Publish to workspace</i> keeps it a version of that file; <i>Publish to organization</i> also shares it, so it shows in <i>Choose element template</i> for everyone.</>}</p>
          : <p className="lh-muted">Camunda Hub sync is off (no <code>CAMUNDA_HUB_CLIENT_SECRET</code>): download the JSON and upload it in Hub.</p>)}
      </div>

      <TableContainer title="Template versions">
        <Table size="md">
          <TableHead><TableRow>
            <TableHeader>Version</TableHeader><TableHeader>Template id</TableHeader><TableHeader>Model</TableHeader>
            <TableHeader>Accuracy at publish</TableHeader><TableHeader>Published</TableHeader><TableHeader>Published to</TableHeader><TableHeader>Camunda Hub</TableHeader><TableHeader />
          </TableRow></TableHead>
          <TableBody>
            {versions.length === 0 && <TableRow><TableCell colSpan={8}>Nothing published yet.</TableCell></TableRow>}
            {versions.map((v) => (
              <TableRow key={v.id}>
                <TableCell><Tag type="blue" size="sm">v{v.version}</Tag></TableCell>
                <TableCell><code>{v.templateId}</code></TableCell>
                <TableCell>{v.modelId} · {v.extractorType}</TableCell>
                <TableCell>{v.accuracy == null ? '—' : `${Math.round(v.accuracy * 1000) / 10}%`}</TableCell>
                <TableCell>{new Date(v.publishedAt).toLocaleString()} by {v.publishedBy}</TableCell>
                <TableCell>{v.hubScope === 'WORKSPACE' ? 'Workspace' : 'Organization'}</TableCell>
                <TableCell>
                  {v.hubVersionKey && <Tag type="green" size="sm" title={`Hub version ${v.hubVersionKey}, ${v.hubSyncedAt}`}>in Hub</Tag>}
                  {!v.hubVersionKey && v.hubError && <Tag type="red" size="sm" title={v.hubError}>failed</Tag>}
                  {!v.hubVersionKey && !v.hubError && <span className="lh-muted">not shared</span>}
                  {hub?.enabled && !v.hubVersionKey && (syncing === v.id
                    ? <InlineLoading description="Publishing..." />
                    : <Button kind="ghost" size="sm" renderIcon={Renew} onClick={() => syncHub(v)}>{v.hubError ? 'Retry' : 'Publish to Hub'}</Button>)}
                </TableCell>
                <TableCell><Button kind="ghost" size="sm" renderIcon={Download}
                  onClick={() => download(`/versions/${v.id}/template`, `${v.templateId}-v${v.version}.json`)}>Template JSON</Button></TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>

      <TableContainer title="Processes using this template" description="Each one is deployed to the cluster and started like any business process.">
        <TableToolbar><TableToolbarContent>
          <Button renderIcon={FlowConnection} disabled={versions.length === 0} onClick={openCreate}>Create process from template</Button>
        </TableToolbarContent></TableToolbar>
        <Table size="md">
          <TableHead><TableRow>
            <TableHeader>Process</TableHeader><TableHeader>Template</TableHeader><TableHeader>Definition</TableHeader>
            <TableHeader>Deployed</TableHeader><TableHeader>Run it</TableHeader>
          </TableRow></TableHead>
          <TableBody>
            {processes.length === 0 && <TableRow><TableCell colSpan={5}>No process yet.</TableCell></TableRow>}
            {processes.map((p) => <ProcessRow key={p.id} p={p} version={versionOf(p.templateVersionId)} />)}
          </TableBody>
        </Table>
      </TableContainer>

      {templateJson && (
        <div>
          <h4 className="lh-h4">Latest element template (v{versions[0].version})</h4>
          <CodeSnippet type="multi" feedback="Copied" maxCollapsedNumberOfRows={14} maxExpandedNumberOfRows={120}>{templateJson}</CodeSnippet>
        </div>
      )}

      <Modal open={modal} modalHeading="Create process from template" primaryButtonText={busy ? 'Deploying...' : 'Create and deploy'}
        secondaryButtonText="Cancel" onRequestClose={() => setModal(false)} onRequestSubmit={createProcess}
        primaryButtonDisabled={busy || !form.processId || !form.versionId}>
        <Stack gap={5}>
          <Select id="cp-layout" labelText="Process" value={form.layout} onChange={(e) => setForm({ ...form, layout: e.target.value })}
            helperText={form.layout === 'MINIMAL'
              ? 'Extract, then "Data ready" or "Needs a check"; a failed extraction ends in "Extraction failed". Add your next step (e.g. an RPA posting) on the "yes" flow, reading extractedData.'
              : 'Extract, then a "Review extraction" user task (group reviewers) for flagged values and failed extractions.'}>
            <SelectItem value="MINIMAL" text="Minimal: extract only" />
            <SelectItem value="REVIEW" text="With review: extract, then a person checks flagged documents" />
          </Select>
          <Select id="cp-version" labelText="Template version" value={form.versionId} onChange={(e) => setForm({ ...form, versionId: e.target.value })}>
            {versions.map((v) => <SelectItem key={v.id} value={v.id} text={`v${v.version} · ${v.modelId}`} />)}
          </Select>
          <TextInput id="cp-id" labelText="Process id" value={form.processId} onChange={(e) => setForm({ ...form, processId: e.target.value })}
            invalid={!!form.processId && !/^[A-Za-z_][A-Za-z0-9_.-]*$/.test(form.processId)} invalidText="Letters, digits, _ . - ; not starting with a digit" />
          <TextInput id="cp-name" labelText="Process name" value={form.processName} onChange={(e) => setForm({ ...form, processName: e.target.value })} />
        </Stack>
      </Modal>
    </Stack>
  );
}

/** One deployed process: start it with a document and follow the instance until it settles. */
function ProcessRow({ p, version }) {
  const { notify } = useApp();
  const [instance, setInstance] = useState(null);
  const [key, setKey] = useState(null);
  const input = useRef(null);
  const timer = useRef(null);

  useEffect(() => () => clearTimeout(timer.current), []);
  const poll = async (k, n = 0) => {
    try {
      const i = await api.get(`/instances/${k}`);
      setInstance(i);
      const waiting = i.elements.some((e) => e.state === 'ACTIVE' && e.id === 'Task_Review');
      if (i.state === 'ACTIVE' && !waiting && n < 40) timer.current = setTimeout(() => poll(k, n + 1), 3000);
    } catch (e) { if (n < 40) timer.current = setTimeout(() => poll(k, n + 1), 3000); }
  };
  const start = async (file) => {
    if (!file) return;
    try {
      const r = await api.upload(`/processes/${p.id}/instances`, file);
      setKey(r.processInstanceKey);
      setInstance(null);
      notify('success', 'Instance started', `${p.processId}: ${r.processInstanceKey}`);
      poll(r.processInstanceKey);
    } catch (e) { notify('error', 'Cannot start', e.message); }
  };
  const vars = instance?.variables ?? {};
  const path = (instance?.elements ?? []).map((e) => e.name).join(' → ');
  return (
    <TableRow>
      <TableCell><strong>{p.processName}</strong><div><code>{p.processId}</code></div></TableCell>
      <TableCell>{version ? `v${version.version}` : '?'}<div className="lh-sub">{p.layout === 'REVIEW' ? 'with review' : 'minimal'}</div></TableCell>
      <TableCell>v{p.processVersion} · <code>{p.processDefinitionKey}</code></TableCell>
      <TableCell>{new Date(p.deployedAt).toLocaleString()}<div>
        <Link href="#" onClick={(e) => { e.preventDefault(); download(`/processes/${p.id}/bpmn`, `${p.processId}.bpmn`); }}>BPMN</Link></div></TableCell>
      <TableCell className="lh-run-cell">
        <input ref={input} type="file" accept=".pdf,.png,.jpg,.jpeg" hidden onChange={(e) => { start(e.target.files[0]); e.target.value = ''; }} />
        <Button size="sm" kind="tertiary" renderIcon={Upload} onClick={() => input.current.click()}>Start with a document</Button>
        {key && (
          <div className="lh-instance">
            <div>Instance <code>{key}</code> · {instance ? <Tag size="sm" type={instance.state === 'COMPLETED' ? 'green' : instance.incidents.length ? 'red' : 'blue'}>{instance.state}</Tag> : <InlineLoading description="starting" />}
              {instance && <Link href={instance.operateUrl} target="_blank" renderIcon={Launch}>Operate</Link>}</div>
            {path && <div className="lh-muted">{path}</div>}
            {vars.extractedData && <pre className="lh-pre">{JSON.stringify(vars.extractedData, null, 2)}</pre>}
            {vars.extractionMissingFields?.length > 0 && <Tag size="sm" type="red">missing: {vars.extractionMissingFields.join(', ')}</Tag>}
            {vars.extractionLowConfidenceFields?.length > 0 && <Tag size="sm" type="magenta">to check: {vars.extractionLowConfidenceFields.join(', ')}</Tag>}
            {vars.extractionError && <Tag size="sm" type="red">{String(vars.extractionError).slice(0, 120)}</Tag>}
            {instance?.incidents?.map((m) => <div key={m} className="lh-error">{m}</div>)}
          </div>
        )}
      </TableCell>
    </TableRow>
  );
}
