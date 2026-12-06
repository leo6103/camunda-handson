import { Select, SelectItem } from '@carbon/react';
import { api } from '../api.js';
import { useApp } from '../App.jsx';
import { ENGINE_LABEL } from './Projects.jsx';

/**
 * "Extraction engine" and "Extraction model", the two selects Camunda Hub shows on its Extract data and Validate
 * extraction tabs. A change is saved on the project right away, like Hub does.
 */
export default function ModelBar({ project, setProject, helper = false }) {
  const { me, notify } = useApp();
  const save = async (patch) => {
    try {
      setProject(await api.put(`/projects/${project.id}`, {
        name: project.name, description: project.description, modelId: project.modelId, extractorType: project.extractorType,
        confidenceThreshold: project.confidenceThreshold, ...patch,
      }));
    } catch (e) { notify('error', 'Cannot change the project', e.message); }
  };
  return (
    <>
      <div>
        <Select id="mb-engine" labelText="Extraction engine" value={project.extractorType} onChange={(e) => save({ extractorType: e.target.value })}
          helperText={helper ? 'The selected engine will be used in BPMN process.' : undefined}>
          {(me?.extractors ?? [project.extractorType]).map((x) => <SelectItem key={x} value={x} text={ENGINE_LABEL[x] ?? x} />)}
        </Select>
      </div>
      <div>
        <Select id="mb-model" labelText={helper ? 'Document extraction model' : 'Extraction model'} value={project.modelId} onChange={(e) => save({ modelId: e.target.value })}
          helperText={helper ? 'The selected model will be used in BPMN process.' : undefined}>
          {(me?.models ?? [project.modelId]).map((m) => <SelectItem key={m} value={m} text={m} />)}
        </Select>
      </div>
    </>
  );
}
