package io.leo.idphub.idp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Everything the hub generates for the cluster: the element template it publishes, the FEEL that
 * types the model's answer, a test process for design-time extraction and a starter process that
 * uses a published template. The runtime is the cluster's own IDP connector (job type below), with
 * the OpenAI-compatible secrets that Hub's IDP already uses, so the hub holds no LLM key.
 */
@Component
public class TemplateGenerator {

  public static final String CONNECTOR_TYPE = "io.camunda:idp-unstructured-connector-template:1";
  public static final String CONNECTOR_TEMPLATE_ID = "io.camunda.connector.IdpUnstructuredExtractionOutBoundTemplate.v1";
  public static final String SECRET_ENDPOINT = "{{secrets.IDP_OPENAI_COMPATIBLE_ENDPOINT}}";
  public static final String SECRET_HEADERS = "{{secrets.IDP_OPENAI_COMPATIBLE_HEADERS}}";
  public static final String TEST_PROCESS_ID = "leo-idp-extract-test";
  public static final Pattern FIELD_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,79}");
  /** Connector failures become this BPMN error, with the message as a variable (Zeebe has no errorMessageVariable). */
  public static final String ERROR_EXPRESSION =
      "=if error = null then null else bpmnError(\"EXTRACTION_FAILED\", error.message, {extractionError: error.message})";

  private final ObjectMapper json;

  public TemplateGenerator(ObjectMapper json) {
    this.json = json;
  }

  // ---- FEEL ----------------------------------------------------------------------------------

  /** FEEL list literal of taxonomy items {name, prompt}; the prompt carries the type hint. */
  public String taxonomyFeel(List<Field> fields) {
    return "=" + taxonomyJson(fields);
  }

  public String taxonomyJson(List<Field> fields) {
    ArrayNode items = json.createArrayNode();
    for (Field f : fields) {
      items.addObject().put("name", f.name).put("prompt", promptFor(f));
    }
    return items.toString();
  }

  public static String promptFor(Field f) {
    return f.prompt.strip() + f.type.promptHint;
  }

  /** FEEL that coerces one raw answer to the field's type; mirrors {@link ResultNormalizer}. */
  static String fieldFeel(Field f) {
    String x = "get value(extractedFields, " + feelString(f.name) + ")";
    return switch (f.type) {
      case STRING -> "{x: " + x + ", s: if x = null then null else trim(string(x)), v: if s = null or s = \"\" then null else s}.v";
      case NUMBER -> "{x: " + x + ", v: if x = null then null else if x instance of number then x"
          + " else number(replace(string(x), \"[^0-9.-]\", \"\"))}.v";
      case DATE -> "{x: " + x + ", s: if x = null then null else trim(string(x)),"
          + " v: if s != null and matches(s, \"^[0-9]{4}-[0-9]{2}-[0-9]{2}$\") and date(s) != null then s else null}.v";
      case BOOLEAN -> "{x: " + x + ", s: if x = null then null else lower case(trim(string(x))),"
          + " v: if x = null then null else if x instance of boolean then x"
          + " else if s = \"true\" or s = \"yes\" then true else if s = \"false\" or s = \"no\" then false else null}.v";
    };
  }

  /**
   * Result expression of the published template: typed values in {@code extractedData}, the names
   * of required fields that came back empty in {@code extractionMissingFields}, token/latency in
   * {@code extractionMetadata}.
   */
  public String resultExpression(List<Field> fields) {
    String data = fields.stream().map(f -> f.name + ": " + fieldFeel(f)).collect(Collectors.joining(",\n    "));
    String required = fields.stream().filter(f -> f.required).map(f -> feelString(f.name)).collect(Collectors.joining(", "));
    return "={\n  extractedData: {\n    " + data + "\n  },\n"
        // parentheses matter: "[for ...]" would be a list literal holding the loop's list, and the filter would not apply
        + "  extractionMissingFields: (for n in [" + required + "] return if get value(extractedData, n) = null then n else null)[item != null],\n"
        + "  extractionMetadata: metadata\n}";
  }

  static String feelString(String s) {
    return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  // ---- element template --------------------------------------------------------------------

  public String templateId(Project p) {
    String slug = p.name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    if (slug.isEmpty()) slug = "project";
    return "leo-idp-" + (slug.length() > 40 ? slug.substring(0, 40) : slug) + "-" + p.id.toString().substring(0, 8);
  }

  /** An element template in the same shape as the ones Hub publishes, plus typed output. */
  public String elementTemplate(Project p, int version) {
    ObjectNode t = json.createObjectNode();
    t.put("$schema", "https://unpkg.com/@camunda/zeebe-element-templates-json-schema/resources/schema.json");
    t.put("name", p.name);
    t.put("id", templateId(p));
    t.put("version", version);
    if (p.description != null && !p.description.isBlank()) t.put("description", p.description);
    t.putObject("category").put("id", "leoIdp").put("name", "Leo IDP Hub");
    t.putArray("appliesTo").add("bpmn:Task");
    t.putObject("elementType").put("value", "bpmn:ServiceTask");
    t.putObject("engines").put("camunda", "^8.8");
    ArrayNode groups = t.putArray("groups");
    groups.addObject().put("id", "input").put("label", "Document");
    groups.addObject().put("id", "output").put("label", "Output");
    groups.addObject().put("id", "error").put("label", "Error handling");
    groups.addObject().put("id", "retries").put("label", "Retries");

    ArrayNode props = t.putArray("properties");
    hidden(props, CONNECTOR_TYPE, binding("zeebe:taskDefinition", "property", "type"));
    hidden(props, taxonomyFeel(p.fields), input("input.taxonomyItems"));
    hidden(props, "={\"modelId\": " + feelString(p.modelId) + "}", input("input.converseData"));
    ObjectNode doc = props.addObject();
    doc.put("label", "Document").put("description", "FEEL expression returning a Camunda document reference")
        .put("group", "input").put("type", "Text").put("feel", "required").put("value", "=document");
    doc.set("binding", input("input.document"));
    doc.putObject("constraints").put("notEmpty", true);
    hidden(props, p.extractorType, input("extractor.type"));
    hidden(props, "openAi", input("ai.type"));
    hidden(props, SECRET_ENDPOINT, input("ai.openAiEndpoint"));
    hidden(props, SECRET_HEADERS, input("ai.openAiHeaders"));
    hidden(props, "2", header("elementTemplateVersion"));
    hidden(props, CONNECTOR_TEMPLATE_ID, header("elementTemplateId"));

    ObjectNode result = props.addObject();
    result.put("label", "Result expression").put("group", "output").put("type", "Text").put("feel", "required")
        .put("description", "Typed values in extractedData, missing required fields in extractionMissingFields")
        .put("value", resultExpression(p.fields));
    result.set("binding", header("resultExpression"));
    ObjectNode error = props.addObject();
    error.put("label", "Error expression").put("group", "error").put("type", "Text").put("feel", "required")
        .put("description", "Connector failures become BPMN error EXTRACTION_FAILED with variable extractionError")
        .put("value", ERROR_EXPRESSION);
    error.set("binding", header("errorExpression"));
    ObjectNode retries = props.addObject();
    retries.put("label", "Retries").put("group", "retries").put("type", "String").put("value", "3");
    retries.set("binding", binding("zeebe:taskDefinition", "property", "retries"));
    ObjectNode backoff = props.addObject();
    backoff.put("label", "Retry backoff").put("group", "retries").put("type", "String").put("value", "PT5S");
    backoff.set("binding", header("retryBackoff"));
    try {
      return json.writerWithDefaultPrettyPrinter().writeValueAsString(t);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private void hidden(ArrayNode props, String value, ObjectNode binding) {
    ObjectNode p = props.addObject();
    p.put("type", "Hidden").put("value", value);
    p.set("binding", binding);
  }

  private ObjectNode binding(String type, String key, String value) {
    return json.createObjectNode().put("type", type).put(key, value);
  }

  private ObjectNode input(String name) {
    return binding("zeebe:input", "name", name);
  }

  private ObjectNode header(String key) {
    return binding("zeebe:taskHeader", "key", key);
  }

  // ---- BPMN --------------------------------------------------------------------------------

  /** Design-time test process: same connector, inputs taken from variables, raw answer returned. */
  public String testProcessXml() {
    String task = """
        <bpmn:serviceTask id="Task_Extract" name="Extract (leo-idp-hub test)">
          <bpmn:extensionElements>
            <zeebe:taskDefinition type="%s" retries="1" />
            <zeebe:ioMapping>
              <zeebe:input source="=taxonomyItems" target="input.taxonomyItems" />
              <zeebe:input source="={&#34;modelId&#34;: modelId}" target="input.converseData" />
              <zeebe:input source="=document" target="input.document" />
              <zeebe:input source="=extractorType" target="extractor.type" />
              <zeebe:input source="openAi" target="ai.type" />
              <zeebe:input source="%s" target="ai.openAiEndpoint" />
              <zeebe:input source="%s" target="ai.openAiHeaders" />
            </zeebe:ioMapping>
            <zeebe:taskHeaders>
              <zeebe:header key="resultExpression" value="={extractedFields: extractedFields, extractionMetadata: metadata}" />
              <zeebe:header key="errorExpression" value="%s" />
            </zeebe:taskHeaders>
          </bpmn:extensionElements>
          <bpmn:incoming>F1</bpmn:incoming>
          <bpmn:outgoing>F2</bpmn:outgoing>
        </bpmn:serviceTask>""".formatted(CONNECTOR_TYPE, SECRET_ENDPOINT, SECRET_HEADERS, xmlAttr(ERROR_EXPRESSION));
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
            xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
            xmlns:zeebe="http://camunda.org/schema/zeebe/1.0" id="Defs_LeoIdpTest" targetNamespace="http://leo6103.com/idp">
          <bpmn:error id="Err_Extraction" name="Extraction failed" errorCode="EXTRACTION_FAILED" />
          <bpmn:process id="%s" name="leo-idp-hub test extraction" isExecutable="true">
            <bpmn:startEvent id="Start"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
            %s
            <bpmn:boundaryEvent id="Boundary_Failed" attachedToRef="Task_Extract">
              <bpmn:extensionElements><zeebe:ioMapping><zeebe:output source="=extractionError" target="extractionError" /></zeebe:ioMapping></bpmn:extensionElements>
              <bpmn:outgoing>F3</bpmn:outgoing>
              <bpmn:errorEventDefinition errorRef="Err_Extraction" />
            </bpmn:boundaryEvent>
            <bpmn:endEvent id="End_Ok"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
            <bpmn:endEvent id="End_Failed"><bpmn:incoming>F3</bpmn:incoming></bpmn:endEvent>
            <bpmn:sequenceFlow id="F1" sourceRef="Start" targetRef="Task_Extract" />
            <bpmn:sequenceFlow id="F2" sourceRef="Task_Extract" targetRef="End_Ok" />
            <bpmn:sequenceFlow id="F3" sourceRef="Boundary_Failed" targetRef="End_Failed" />
          </bpmn:process>
          <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="P" bpmnElement="%s">
            <bpmndi:BPMNShape id="Start_di" bpmnElement="Start"><dc:Bounds x="152" y="102" width="36" height="36" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Task_Extract_di" bpmnElement="Task_Extract"><dc:Bounds x="240" y="80" width="100" height="80" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Boundary_Failed_di" bpmnElement="Boundary_Failed"><dc:Bounds x="272" y="142" width="36" height="36" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Ok_di" bpmnElement="End_Ok"><dc:Bounds x="392" y="102" width="36" height="36" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Failed_di" bpmnElement="End_Failed"><dc:Bounds x="392" y="212" width="36" height="36" /></bpmndi:BPMNShape>
            <bpmndi:BPMNEdge id="F1_di" bpmnElement="F1"><di:waypoint x="188" y="120" /><di:waypoint x="240" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F2_di" bpmnElement="F2"><di:waypoint x="340" y="120" /><di:waypoint x="392" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F3_di" bpmnElement="F3"><di:waypoint x="290" y="178" /><di:waypoint x="290" y="230" /><di:waypoint x="392" y="230" /></bpmndi:BPMNEdge>
          </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
        </bpmn:definitions>
        """.formatted(TEST_PROCESS_ID, task, TEST_PROCESS_ID);
  }

  /**
   * A new process that applies a published template version: extract, then a review task when a
   * required field is missing or the extraction failed. Inputs and headers are exactly what the
   * template sets, and the task carries zeebe:modelerTemplate so Hub/Modeler show it as applied.
   */
  public String starterProcessXml(TemplateVersion tv, Project p, String processId, String processName) {
    String task = """
        <bpmn:serviceTask id="Task_Extract" name="%s" zeebe:modelerTemplate="%s" zeebe:modelerTemplateVersion="%d">
          <bpmn:extensionElements>
            <zeebe:taskDefinition type="%s" retries="3" />
            <zeebe:ioMapping>
              <zeebe:input source="%s" target="input.taxonomyItems" />
              <zeebe:input source="%s" target="input.converseData" />
              <zeebe:input source="=document" target="input.document" />
              <zeebe:input source="%s" target="extractor.type" />
              <zeebe:input source="openAi" target="ai.type" />
              <zeebe:input source="%s" target="ai.openAiEndpoint" />
              <zeebe:input source="%s" target="ai.openAiHeaders" />
            </zeebe:ioMapping>
            <zeebe:taskHeaders>
              <zeebe:header key="elementTemplateVersion" value="2" />
              <zeebe:header key="elementTemplateId" value="%s" />
              <zeebe:header key="resultExpression" value="%s" />
              <zeebe:header key="errorExpression" value="%s" />
              <zeebe:header key="retryBackoff" value="PT5S" />
            </zeebe:taskHeaders>
          </bpmn:extensionElements>
          <bpmn:incoming>F_Start</bpmn:incoming>
          <bpmn:outgoing>F_ToGateway</bpmn:outgoing>
        </bpmn:serviceTask>""".formatted(
        xmlAttr("Extract: " + p.name), xmlAttr(tv.templateId), tv.version, CONNECTOR_TYPE,
        xmlAttr(taxonomyFeel(p.fields)), xmlAttr("={\"modelId\": " + feelString(p.modelId) + "}"),
        xmlAttr(p.extractorType), SECRET_ENDPOINT, SECRET_HEADERS, CONNECTOR_TEMPLATE_ID,
        xmlAttr(resultExpression(p.fields)), xmlAttr(ERROR_EXPRESSION));
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
            xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
            xmlns:zeebe="http://camunda.org/schema/zeebe/1.0" xmlns:modeler="http://camunda.org/schema/modeler/1.0"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" id="Defs_%s" targetNamespace="http://leo6103.com/idp"
            exporter="leo-idp-hub" exporterVersion="0.1" modeler:executionPlatform="Camunda Cloud" modeler:executionPlatformVersion="8.10.0">
          <bpmn:error id="Err_Extraction" name="Extraction failed" errorCode="EXTRACTION_FAILED" />
          <bpmn:process id="%s" name="%s" isExecutable="true">
            <bpmn:documentation>Generated by leo-idp-hub from template %s v%d.</bpmn:documentation>
            <bpmn:startEvent id="Start" name="Document received"><bpmn:outgoing>F_Start</bpmn:outgoing></bpmn:startEvent>
            %s
            <bpmn:boundaryEvent id="Boundary_Failed" name="Extraction failed" attachedToRef="Task_Extract">
              <bpmn:extensionElements><zeebe:ioMapping><zeebe:output source="=extractionError" target="extractionError" /></zeebe:ioMapping></bpmn:extensionElements>
              <bpmn:outgoing>F_Failed</bpmn:outgoing>
              <bpmn:errorEventDefinition errorRef="Err_Extraction" />
            </bpmn:boundaryEvent>
            <bpmn:exclusiveGateway id="Gw_Complete" name="All required fields?" default="F_Incomplete">
              <bpmn:incoming>F_ToGateway</bpmn:incoming><bpmn:outgoing>F_Complete</bpmn:outgoing><bpmn:outgoing>F_Incomplete</bpmn:outgoing>
            </bpmn:exclusiveGateway>
            <bpmn:userTask id="Task_Review" name="Review extraction">
              <bpmn:extensionElements><zeebe:userTask /><zeebe:assignmentDefinition candidateGroups="reviewers" /></bpmn:extensionElements>
              <bpmn:incoming>F_Incomplete</bpmn:incoming><bpmn:incoming>F_Failed</bpmn:incoming><bpmn:outgoing>F_Reviewed</bpmn:outgoing>
            </bpmn:userTask>
            <bpmn:endEvent id="End_Extracted" name="Data extracted"><bpmn:incoming>F_Complete</bpmn:incoming></bpmn:endEvent>
            <bpmn:endEvent id="End_Reviewed" name="Reviewed"><bpmn:incoming>F_Reviewed</bpmn:incoming></bpmn:endEvent>
            <bpmn:sequenceFlow id="F_Start" sourceRef="Start" targetRef="Task_Extract" />
            <bpmn:sequenceFlow id="F_ToGateway" sourceRef="Task_Extract" targetRef="Gw_Complete" />
            <bpmn:sequenceFlow id="F_Complete" name="yes" sourceRef="Gw_Complete" targetRef="End_Extracted">
              <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression">=count(extractionMissingFields) = 0</bpmn:conditionExpression>
            </bpmn:sequenceFlow>
            <bpmn:sequenceFlow id="F_Incomplete" name="no" sourceRef="Gw_Complete" targetRef="Task_Review" />
            <bpmn:sequenceFlow id="F_Failed" sourceRef="Boundary_Failed" targetRef="Task_Review" />
            <bpmn:sequenceFlow id="F_Reviewed" sourceRef="Task_Review" targetRef="End_Reviewed" />
          </bpmn:process>
          <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="P" bpmnElement="%s">
            <bpmndi:BPMNShape id="Start_di" bpmnElement="Start"><dc:Bounds x="152" y="102" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="125" y="145" width="90" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Task_Extract_di" bpmnElement="Task_Extract"><dc:Bounds x="240" y="80" width="100" height="80" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Boundary_Failed_di" bpmnElement="Boundary_Failed"><dc:Bounds x="272" y="142" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="200" y="185" width="84" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Gw_Complete_di" bpmnElement="Gw_Complete" isMarkerVisible="true"><dc:Bounds x="395" y="95" width="50" height="50" /><bpmndi:BPMNLabel><dc:Bounds x="372" y="65" width="96" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Task_Review_di" bpmnElement="Task_Review"><dc:Bounds x="370" y="220" width="100" height="80" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Extracted_di" bpmnElement="End_Extracted"><dc:Bounds x="512" y="102" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="494" y="145" width="72" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Reviewed_di" bpmnElement="End_Reviewed"><dc:Bounds x="512" y="242" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="504" y="285" width="52" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNEdge id="F_Start_di" bpmnElement="F_Start"><di:waypoint x="188" y="120" /><di:waypoint x="240" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_ToGateway_di" bpmnElement="F_ToGateway"><di:waypoint x="340" y="120" /><di:waypoint x="395" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Complete_di" bpmnElement="F_Complete"><di:waypoint x="445" y="120" /><di:waypoint x="512" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Incomplete_di" bpmnElement="F_Incomplete"><di:waypoint x="420" y="145" /><di:waypoint x="420" y="220" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Failed_di" bpmnElement="F_Failed"><di:waypoint x="290" y="178" /><di:waypoint x="290" y="260" /><di:waypoint x="370" y="260" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Reviewed_di" bpmnElement="F_Reviewed"><di:waypoint x="470" y="260" /><di:waypoint x="512" y="260" /></bpmndi:BPMNEdge>
          </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
        </bpmn:definitions>
        """.formatted(processId, processId, xmlAttr(processName), xmlText(tv.templateId), tv.version, task, processId);
  }

  static String xmlAttr(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&#34;")
        .replace("\n", "&#10;").replace("\r", "");
  }

  static String xmlText(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
