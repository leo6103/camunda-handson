import { useEffect, useState } from 'react';
import {
  Stack, Tag, Tile, Link, Table, TableHead, TableRow, TableHeader, TableBody, TableCell, TableContainer,
} from '@carbon/react';
import { Launch } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';

/** Every extraction this project ran: the start of the run-time view Hub does not have. */
export default function Runs({ project, documents }) {
  const { notify } = useApp();
  const [runs, setRuns] = useState([]);
  useEffect(() => { api.get(`/projects/${project.id}/runs`).then(setRuns).catch((e) => notify('error', 'Cannot load runs', e.message)); }, [project.id]);
  const name = (id) => documents.find((d) => d.id === id)?.fileName ?? id;
  const ok = runs.filter((r) => r.status === 'COMPLETED');
  const tokens = ok.reduce((a, r) => a + (r.totalTokens ?? 0), 0);
  const avg = ok.length ? ok.reduce((a, r) => a + r.latencyMs, 0) / ok.length / 1000 : 0;
  return (
    <Stack gap={6}>
      <div className="lh-kpis">
        <Tile><div className="lh-kpi">{runs.length}</div><div className="lh-muted">runs (last 50)</div></Tile>
        <Tile><div className="lh-kpi">{runs.length ? Math.round((ok.length / runs.length) * 100) : 0}%</div><div className="lh-muted">completed</div></Tile>
        <Tile><div className="lh-kpi">{tokens.toLocaleString()}</div><div className="lh-muted">tokens</div></Tile>
        <Tile><div className="lh-kpi">{avg.toFixed(1)} s</div><div className="lh-muted">average latency</div></Tile>
      </div>
      <TableContainer title="Extraction runs">
        <Table size="sm">
          <TableHead><TableRow>
            <TableHeader>When</TableHeader><TableHeader>Document</TableHeader><TableHeader>Model</TableHeader>
            <TableHeader>Status</TableHeader><TableHeader>Tokens</TableHeader><TableHeader>Latency</TableHeader><TableHeader>Instance</TableHeader>
          </TableRow></TableHead>
          <TableBody>
            {runs.map((r) => (
              <TableRow key={r.id}>
                <TableCell>{new Date(r.startedAt).toLocaleString()} · {r.startedBy}</TableCell>
                <TableCell>{name(r.documentId)}</TableCell>
                <TableCell>{r.modelId} · {r.extractorType}
                  {r.kind && r.kind !== 'EXTRACT' && <Tag size="sm" type="cool-gray">{r.kind === 'COMPARE' ? 'comparison' : 'test case run'}</Tag>}
                  {r.reviewedAt && <Tag size="sm" type="teal" title={`${r.reviewedBy}, ${new Date(r.reviewedAt).toLocaleString()}`}>reviewed</Tag>}</TableCell>
                <TableCell>{r.status === 'COMPLETED' ? <Tag size="sm" type="green">completed</Tag> : <Tag size="sm" type="red" title={r.error}>failed</Tag>}
                  {r.error && <div className="lh-error">{r.error.slice(0, 140)}</div>}</TableCell>
                <TableCell>{r.totalTokens ?? '—'}</TableCell>
                <TableCell>{(r.latencyMs / 1000).toFixed(1)} s</TableCell>
                <TableCell>{r.operateUrl && <Link href={r.operateUrl} target="_blank" renderIcon={Launch}>{r.processInstanceKey}</Link>}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
  );
}
