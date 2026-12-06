import { useState } from 'react';
import {
  Stack, Button, Tile, ProgressBar, Tag, InlineLoading, Table, TableHead, TableRow, TableHeader, TableBody,
  TableCell, TableContainer,
} from '@carbon/react';
import { Play, CheckmarkFilled, ErrorFilled } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';

const show = (v) => (v === null || v === undefined ? 'null' : String(v));

export default function Validate({ project, documents, validation, setValidation }) {
  const { notify } = useApp();
  const [busy, setBusy] = useState(false);
  const cases = documents.filter((d) => d.expected).length;
  const run = async () => {
    setBusy(true);
    try { setValidation(await api.post(`/projects/${project.id}/validate`)); }
    catch (e) { notify('error', 'Validation failed', e.message); }
    setBusy(false);
  };
  const pct = validation ? Math.round(validation.accuracy * 1000) / 10 : null;
  return (
    <Stack gap={6}>
      <Tile className="lh-tile">
        <Stack gap={4}>
          <div className="lh-row">
            <div>
              <h3 className="lh-h3">Field accuracy across test cases</h3>
              <p className="lh-muted">Runs every document that has expected values with the current fields, model ({project.modelId}) and engine, and compares field by field after typing (so "12,480.00" equals 12480).</p>
            </div>
            <Button renderIcon={Play} disabled={busy || cases === 0} onClick={run}>Test {cases} document{cases === 1 ? '' : 's'}</Button>
          </div>
          {busy && <InlineLoading description="Extracting each test document through the cluster..." />}
          {validation && (
            <ProgressBar label={`${validation.fieldsPassed} of ${validation.fieldsChecked} fields match (${pct}%)`}
              value={validation.fieldsPassed} max={Math.max(1, validation.fieldsChecked)}
              status={validation.fieldsPassed === validation.fieldsChecked ? 'finished' : 'active'}
              helperText="Publish uses this accuracy as the version's quality note." />
          )}
          {cases === 0 && <p className="lh-muted">No test cases yet: extract a document and use "Save as test case".</p>}
        </Stack>
      </Tile>
      {validation?.cases.map((c) => (
        <TableContainer key={c.documentId} title={c.fileName}
          description={c.status === 'COMPLETED' ? `${c.checks.filter((x) => x.passed).length}/${c.checks.length} fields` : `failed: ${c.error}`}>
          <Table size="sm">
            <TableHead><TableRow><TableHeader>Field</TableHeader><TableHeader>Extracted</TableHeader><TableHeader>Expected</TableHeader><TableHeader>Result</TableHeader></TableRow></TableHead>
            <TableBody>
              {c.checks.map((x) => (
                <TableRow key={x.field}>
                  <TableCell><code>{x.field}</code></TableCell>
                  <TableCell><code>{show(x.actual)}</code></TableCell>
                  <TableCell><code>{show(x.expected)}</code></TableCell>
                  <TableCell>{x.passed
                    ? <Tag type="green" size="sm" renderIcon={CheckmarkFilled}>pass</Tag>
                    : <Tag type="red" size="sm" renderIcon={ErrorFilled}>fail</Tag>}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      ))}
    </Stack>
  );
}
