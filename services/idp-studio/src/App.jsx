import { useMemo, useState } from 'react';
import {
  Header, HeaderName, HeaderGlobalBar, HeaderGlobalAction, SkipToContent, Content,
  Breadcrumb, BreadcrumbItem, Tabs, TabList, Tab, TabPanels, TabPanel,
  Button, InlineNotification, Tag, Tile, Select, SelectItem, TextInput, TextArea,
  Table, TableHead, TableRow, TableHeader, TableBody, TableCell, TableContainer,
  TableToolbar, TableToolbarContent, FileUploaderDropContainer, CodeSnippet,
  Grid, Column, Stack, Toggle, ProgressBar,
} from '@carbon/react';
import { Add, Play, Upload, DocumentPdf, Launch, Rocket, Settings } from '@carbon/icons-react';
import { project, providers, fieldTypes, fields, documents, sampleExtraction, evaluation, buildElementTemplate } from './data.js';

const HUB_URL = 'https://camunda-hub.leo6103.com';
const INACTIVE = 'Preview: inactive until the extraction backend is connected';

const statusTag = { Pass: 'green', Caution: 'warm-gray', Fail: 'red' };
const confTag = (c) => (c >= 0.9 ? 'green' : c >= 0.75 ? 'warm-gray' : 'red');

function PreviewBanner() {
  return (
    <InlineNotification
      kind="info"
      lowContrast
      hideCloseButton
      title="Preview"
      subtitle="This is the UI of the IDP building block only. Upload, extraction, evaluation and publishing are inactive; data on screen is sample data."
      className="idp-banner"
    />
  );
}

function UploadTab() {
  return (
    <Stack gap={6}>
      <FileUploaderDropContainer
        labelText="Drag PDF or image files here, or click to upload (max 10 MB each)"
        accept={['.pdf', '.png', '.jpg']}
        multiple
        disabled
      />
      <TableContainer title="Sample documents" description="Documents used to design and evaluate the extraction.">
        <Table size="md">
          <TableHead>
            <TableRow>
              <TableHeader>Name</TableHeader><TableHeader>Kind</TableHeader><TableHeader>Pages</TableHeader>
              <TableHeader>Size</TableHeader><TableHeader>Uploaded</TableHeader>
            </TableRow>
          </TableHead>
          <TableBody>
            {documents.map((d) => (
              <TableRow key={d.id}>
                <TableCell><span className="idp-doc"><DocumentPdf /> {d.name}</span></TableCell>
                <TableCell><Tag size="sm" type={d.kind === 'scanned' ? 'purple' : 'cool-gray'}>{d.kind}</Tag></TableCell>
                <TableCell>{d.pages}</TableCell><TableCell>{d.size}</TableCell><TableCell>{d.uploaded}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
  );
}

function ExtractTab({ doc, setDoc }) {
  return (
    <Grid condensed className="idp-grid">
      <Column lg={9} md={8} sm={4}>
        <TableContainer title="Extraction fields" description="Each field becomes a taxonomy item {name, prompt} of the idp-extraction connector.">
          <TableToolbar>
            <TableToolbarContent>
              <Button kind="primary" size="sm" renderIcon={Add} disabled title={INACTIVE}>Add field</Button>
            </TableToolbarContent>
          </TableToolbar>
          <Table size="md">
            <TableHead>
              <TableRow>
                <TableHeader>Field</TableHeader><TableHeader>Type</TableHeader><TableHeader>Prompt</TableHeader><TableHeader>Required</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {fields.map((f) => (
                <TableRow key={f.id}>
                  <TableCell><code>{f.name}</code></TableCell>
                  <TableCell>
                    <Select id={`type-${f.id}`} labelText="" hideLabel size="sm" defaultValue={f.type} disabled>
                      {fieldTypes.map((t) => <SelectItem key={t} value={t} text={t} />)}
                    </Select>
                  </TableCell>
                  <TableCell className="idp-prompt">{f.prompt}</TableCell>
                  <TableCell><Toggle id={`req-${f.id}`} size="sm" labelA="" labelB="" hideLabel toggled={f.required} disabled /></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      </Column>
      <Column lg={7} md={8} sm={4}>
        <Tile className="idp-result">
          <Stack gap={5}>
            <Select id="doc" labelText="Test document" value={doc} onChange={(e) => setDoc(e.target.value)}>
              {documents.map((d) => <SelectItem key={d.id} value={d.id} text={d.name} />)}
            </Select>
            <div className="idp-docview" aria-label="Document preview">
              <DocumentPdf size={48} />
              <p>Document preview</p>
              <p className="idp-muted">renders here once upload is active</p>
            </div>
            <Button kind="secondary" renderIcon={Play} disabled title={INACTIVE}>Extract from this document</Button>
            <div className="idp-sample">
              <h4>Sample result <Tag size="sm" type="cool-gray">not a real run</Tag></h4>
              <dl>
                {fields.map((f) => (
                  <div key={f.id} className="idp-kv">
                    <dt><code>{f.name}</code></dt>
                    <dd>
                      {sampleExtraction[f.name]?.value ?? '—'}
                      {sampleExtraction[f.name] && (
                        <Tag size="sm" type={confTag(sampleExtraction[f.name].confidence)}>
                          {Math.round(sampleExtraction[f.name].confidence * 100)}%
                        </Tag>
                      )}
                    </dd>
                  </div>
                ))}
              </dl>
            </div>
          </Stack>
        </Tile>
      </Column>
    </Grid>
  );
}

function EvaluateTab() {
  const total = evaluation.reduce((a, e) => a + e.expected, 0);
  const matched = evaluation.reduce((a, e) => a + e.matched, 0);
  return (
    <Stack gap={6}>
      <Tile>
        <Stack gap={4}>
          <h4>Field accuracy across test cases <Tag size="sm" type="cool-gray">sample</Tag></h4>
          <ProgressBar label={`${matched} of ${total} expected values matched`} value={matched} max={total} helperText="A test case passes when every required field matches its expected value." />
        </Stack>
      </Tile>
      <TableContainer title="Test cases" description="Expected values per document; a run compares the extraction against them.">
        <TableToolbar>
          <TableToolbarContent>
            <Button kind="primary" size="sm" renderIcon={Play} disabled title={INACTIVE}>Run all test cases</Button>
          </TableToolbarContent>
        </TableToolbar>
        <Table size="md">
          <TableHead>
            <TableRow><TableHeader>Document</TableHeader><TableHeader>Matched</TableHeader><TableHeader>Result</TableHeader></TableRow>
          </TableHead>
          <TableBody>
            {evaluation.map((e) => (
              <TableRow key={e.id}>
                <TableCell>{e.document}</TableCell>
                <TableCell>{e.matched} / {e.expected}</TableCell>
                <TableCell><Tag size="sm" type={statusTag[e.status]}>{e.status}</Tag></TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
  );
}

function PublishTab({ providerId }) {
  const template = useMemo(() => JSON.stringify(buildElementTemplate(project, fields, providerId), null, 2), [providerId]);
  return (
    <Stack gap={6}>
      <Tile>
        <Stack gap={4}>
          <h4>What publishing does</h4>
          <ol className="idp-steps">
            <li>Freezes the fields and provider as version <strong>{project.version + 1}</strong> of this building block.</li>
            <li>Generates an element template for the open <code>idp-extraction</code> connector (task type <code>io.camunda:idp-extraction-connector-template:1</code>).</li>
            <li>Uploads it to the workspace <strong>{project.workspace}</strong> in Hub, so modelers can apply it to any service task.</li>
          </ol>
          <div><Button renderIcon={Rocket} disabled title={INACTIVE}>Publish to Hub</Button></div>
        </Stack>
      </Tile>
      <div>
        <h4 className="idp-h4">Element template preview (generated from the fields above)</h4>
        <CodeSnippet type="multi" feedback="Copied" maxCollapsedNumberOfRows={18} maxExpandedNumberOfRows={80}>{template}</CodeSnippet>
      </div>
    </Stack>
  );
}

function SettingsTab({ providerId, setProviderId }) {
  const p = providers.find((x) => x.id === providerId);
  return (
    <Grid condensed className="idp-grid">
      <Column lg={8} md={8} sm={4}>
        <Stack gap={6}>
          <Select id="provider" labelText="Extraction provider" value={providerId} onChange={(e) => setProviderId(e.target.value)} helperText={p.hint}>
            {providers.map((x) => <SelectItem key={x.id} value={x.id} text={x.label} />)}
          </Select>
          {p.fields.map((f) => (
            <TextInput key={f} id={`pf-${f}`} labelText={f} placeholder={f.includes('secret') ? '{{secrets.IDP_...}}' : ''} disabled />
          ))}
          <TextInput id="env" labelText="Deployment environment" value={project.environment} readOnly helperText="Extraction runs on this cluster's Connectors runtime." />
          <TextArea id="desc" labelText="Description" defaultValue={project.description} disabled rows={3} />
          <div><Button kind="secondary" renderIcon={Settings} disabled title={INACTIVE}>Save settings</Button></div>
        </Stack>
      </Column>
    </Grid>
  );
}

export default function App() {
  const [doc, setDoc] = useState(documents[0].id);
  const [providerId, setProviderId] = useState(providers[0].id);
  return (
    <>
      <Header aria-label="IDP Studio">
        <SkipToContent />
        <HeaderName href="#" prefix="Camunda">IDP Studio</HeaderName>
        <Tag size="sm" type="purple" className="idp-header-tag">preview</Tag>
        <HeaderGlobalBar>
          <HeaderGlobalAction aria-label="Open Hub" tooltipAlignment="end" onClick={() => window.open(HUB_URL, '_blank')}>
            <Launch size={20} />
          </HeaderGlobalAction>
        </HeaderGlobalBar>
      </Header>
      <Content className="idp-content">
        <Stack gap={6}>
          <Breadcrumb noTrailingSlash>
            <BreadcrumbItem href={HUB_URL}>Hub</BreadcrumbItem>
            <BreadcrumbItem href="#">{project.workspace}</BreadcrumbItem>
            <BreadcrumbItem href="#">IDP building blocks</BreadcrumbItem>
            <BreadcrumbItem isCurrentPage>{project.name}</BreadcrumbItem>
          </Breadcrumb>
          <div className="idp-title">
            <div>
              <h2>{project.name}</h2>
              <p className="idp-muted">{project.description}</p>
              <div className="idp-tags">
                <Tag type="blue">structured extraction</Tag>
                <Tag type="cool-gray">{project.status}</Tag>
                <Tag type="teal">env: {project.environment}</Tag>
              </div>
            </div>
            <div className="idp-actions">
              <Button kind="tertiary" renderIcon={Upload} disabled title={INACTIVE}>Upload documents</Button>
              <Button kind="primary" renderIcon={Play} disabled title={INACTIVE}>Run extraction</Button>
            </div>
          </div>
          <PreviewBanner />
          <Tabs>
            <TabList aria-label="IDP building block sections" contained>
              <Tab>Upload</Tab><Tab>Extract</Tab><Tab>Evaluate</Tab><Tab>Publish</Tab><Tab>Settings</Tab>
            </TabList>
            <TabPanels>
              <TabPanel><UploadTab /></TabPanel>
              <TabPanel><ExtractTab doc={doc} setDoc={setDoc} /></TabPanel>
              <TabPanel><EvaluateTab /></TabPanel>
              <TabPanel><PublishTab providerId={providerId} /></TabPanel>
              <TabPanel><SettingsTab providerId={providerId} setProviderId={setProviderId} /></TabPanel>
            </TabPanels>
          </Tabs>
        </Stack>
      </Content>
    </>
  );
}
