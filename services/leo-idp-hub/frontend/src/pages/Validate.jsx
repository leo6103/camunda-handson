import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Stack, Button, Tile, Tag, InlineLoading, Table, TableHead, TableRow, TableHeader, TableBody, TableCell,
  TableContainer, TableExpandHeader, TableExpandRow, TableExpandedRow, Search, Checkbox, Link,
} from '@carbon/react';
import { CheckmarkFilled, ErrorFilled, HelpFilled, Compare as CompareIcon } from '@carbon/icons-react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import ModelBar from './ModelBar.jsx';

const show = (v) => (v === null || v === undefined ? 'null' : String(v));
const pct1 = (x) => `${Math.round(x * 1000) / 10}%`;

/** The checks of one field over every test document: [{documentId, fileName, actual, expected, passed}]. */
function checksOf(validation, name) {
  if (!validation) return [];
  return validation.cases.flatMap((c) => c.checks.filter((x) => x.field === name).map((x) => ({ ...x, documentId: c.documentId, fileName: c.fileName })));
}

/**
 * Same screen as Camunda Hub's "Validate extraction": engine and model, Test documents, the field extraction
 * summary, a search box and a table of fields with their test case results that opens to one line per document.
 * Extra on top of Hub: the comparison of several models below.
 */
export default function Validate({ project, setProject, documents, validation, setValidation, comparison, setComparison }) {
  const { notify } = useApp();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [q, setQ] = useState('');
  const [open, setOpen] = useState({});
  const cases = documents.filter((d) => d.expected).length;
  const run = async () => {
    setBusy(true);
    try { setValidation(await api.post(`/projects/${project.id}/validate`)); }
    catch (e) { notify('error', 'Validation failed', e.message); }
    setBusy(false);
  };
  const failed = validation ? validation.fieldsChecked - validation.fieldsPassed : 0;
  const share = (n) => (validation && validation.fieldsChecked ? pct1(n / validation.fieldsChecked) : '0.0%');
  const shown = project.fields.filter((f) => f.name.toLowerCase().includes(q.toLowerCase()));

  return (
    <Stack gap={6}>
      <div className="lh-vbar">
        <ModelBar project={project} setProject={setProject} helper />
        <div className="lh-vbar-test">
          <Button kind="tertiary" disabled={busy || cases === 0} onClick={run}>Test documents</Button>
        </div>
        <div className="lh-vbar-sum">
          <span>Field extraction summary</span>
          <span className="lh-ok"><CheckmarkFilled /> {share(validation?.fieldsPassed ?? 0)} <span className="lh-muted">({validation?.fieldsPassed ?? 0})</span></span>
          <span className="lh-bad"><ErrorFilled /> {share(failed)} <span className="lh-muted">({failed})</span></span>
        </div>
      </div>
      {busy && <InlineLoading description="Extracting each test document through the cluster..." />}
      {cases === 0 && <p className="lh-muted">No test cases yet: extract a document and use "Save as test case".</p>}

      <Search id="vsearch" size="lg" labelText="Search by extraction field" placeholder="Search by extraction field" value={q}
        onChange={(e) => setQ(e.target.value)} className="lh-vsearch" />

      <TableContainer>
        <Table size="lg">
          <TableHead><TableRow>
            <TableExpandHeader />
            <TableHeader>Field</TableHeader><TableHeader>Prompt</TableHeader><TableHeader>Test Case Results</TableHeader><TableHeader />
          </TableRow></TableHead>
          <TableBody>
            {shown.length === 0 && <TableRow><TableCell colSpan={5}>No fields.</TableCell></TableRow>}
            {shown.flatMap((f) => {
              const checks = checksOf(validation, f.name);
              const ok = checks.filter((x) => x.passed).length;
              const ko = checks.length - ok;
              const isOpen = !!open[f.name];
              return [
                <TableExpandRow key={f.name} ariaLabel={`Show ${f.name}`} isExpanded={isOpen} onExpand={() => setOpen({ ...open, [f.name]: !isOpen })}>
                  <TableCell>{f.name}</TableCell>
                  <TableCell>{f.prompt}</TableCell>
                  <TableCell>
                    {checks.length === 0 && <span className="lh-muted"><HelpFilled /> Test documents to see result</span>}
                    {ok > 0 && <span className="lh-ok"><CheckmarkFilled /> {ok}</span>}
                    {ko > 0 && <span className="lh-bad"><ErrorFilled /> {ko}</span>}
                  </TableCell>
                  <TableCell><Link href="#" onClick={(e) => { e.preventDefault(); navigate(`/projects/${project.id}/extract`); }}>Edit</Link></TableCell>
                </TableExpandRow>,
                isOpen && (
                  <TableExpandedRow key={`${f.name}-x`} colSpan={5}>
                    {checks.length === 0
                      ? <p className="lh-muted">No result yet for this field.</p>
                      : (
                        <Table size="sm">
                          <TableHead><TableRow><TableHeader>Document name</TableHeader><TableHeader>Extracted value</TableHeader></TableRow></TableHead>
                          <TableBody>
                            {checks.map((x) => (
                              <TableRow key={x.documentId}>
                                <TableCell>{x.fileName}</TableCell>
                                <TableCell>
                                  <span className={x.passed ? 'lh-ok' : 'lh-bad'}>{x.passed ? <CheckmarkFilled /> : <ErrorFilled />} {show(x.actual)}</span>
                                  <div className="lh-muted">Expected value: {show(x.expected)}</div>
                                </TableCell>
                              </TableRow>
                            ))}
                          </TableBody>
                        </Table>
                      )}
                  </TableExpandedRow>
                ),
              ].filter(Boolean);
            })}
          </TableBody>
        </Table>
      </TableContainer>
      {validation && <p className="lh-muted">Publish uses this accuracy ({pct1(validation.accuracy)}) as the version's quality note.</p>}

      <Compare project={project} cases={cases} comparison={comparison} setComparison={setComparison} />
    </Stack>
  );
}

/** Not in Hub: the same test cases run with several models, one column per model, the best accuracy marked. */
function Compare({ project, cases, comparison, setComparison }) {
  const { me, notify } = useApp();
  const [picked, setPicked] = useState([project.modelId]);
  const [busy, setBusy] = useState(false);
  const models = me?.models ?? [];
  const toggle = (m, on) => setPicked(on ? [...picked, m] : picked.filter((x) => x !== m));
  const run = async () => {
    setBusy(true);
    try { setComparison(await api.post(`/projects/${project.id}/compare`, { models: picked })); }
    catch (e) { notify('error', 'Comparison failed', e.message); }
    setBusy(false);
  };
  const best = comparison ? Math.max(...comparison.map((c) => c.accuracy)) : 0;
  const fieldRow = (name, c) => c.fields.find((f) => f.field === name);
  return (
    <Tile className="lh-tile">
      <Stack gap={4}>
        <div className="lh-row">
          <div>
            <h3 className="lh-h3">Compare models <Tag size="sm" type="purple">not in Hub</Tag></h3>
            <p className="lh-muted">Runs the same {cases} test case{cases === 1 ? '' : 's'} with each model you tick (two to four) and puts the results side by side, so you can see what a cheaper model costs in accuracy.</p>
          </div>
          <Button kind="secondary" renderIcon={CompareIcon} disabled={busy || picked.length < 2 || picked.length > 4 || cases === 0} onClick={run}>
            Compare {picked.length} models
          </Button>
        </div>
        <div className="lh-models">
          {models.map((m) => <Checkbox key={m} id={`cmp-${m}`} labelText={m} checked={picked.includes(m)} onChange={(_, { checked }) => toggle(m, checked)} />)}
        </div>
        {busy && <InlineLoading description={`Extracting every test document with ${picked.length} models through the cluster...`} />}
        {comparison && (
          <TableContainer>
            <Table size="sm">
              <TableHead><TableRow>
                <TableHeader>Field (fields matching)</TableHeader>
                {comparison.map((c) => <TableHeader key={c.modelId}>{c.modelId}</TableHeader>)}
              </TableRow></TableHead>
              <TableBody>
                {project.fields.map((f) => (
                  <TableRow key={f.name}>
                    <TableCell><code>{f.name}</code></TableCell>
                    {comparison.map((c) => {
                      const x = fieldRow(f.name, c);
                      if (!x || x.checked === 0) return <TableCell key={c.modelId}>—</TableCell>;
                      return <TableCell key={c.modelId}><Tag size="sm" type={x.passed === x.checked ? 'green' : 'red'}>{x.passed}/{x.checked}</Tag></TableCell>;
                    })}
                  </TableRow>
                ))}
                <TableRow className="lh-total">
                  <TableCell><strong>Accuracy</strong></TableCell>
                  {comparison.map((c) => (
                    <TableCell key={c.modelId}><strong>{pct1(c.accuracy)}</strong> {c.accuracy === best && comparison.length > 1 && <Tag size="sm" type="blue">best</Tag>}</TableCell>
                  ))}
                </TableRow>
                <TableRow><TableCell>Tokens</TableCell>{comparison.map((c) => <TableCell key={c.modelId}>{c.totalTokens.toLocaleString()}</TableCell>)}</TableRow>
                <TableRow><TableCell>Average latency per document</TableCell>{comparison.map((c) => <TableCell key={c.modelId}>{(c.averageLatencyMs / 1000).toFixed(1)} s</TableCell>)}</TableRow>
                <TableRow><TableCell>Failed runs</TableCell>{comparison.map((c) => <TableCell key={c.modelId}>{c.failedRuns}</TableCell>)}</TableRow>
              </TableBody>
            </Table>
          </TableContainer>
        )}
      </Stack>
    </Tile>
  );
}
