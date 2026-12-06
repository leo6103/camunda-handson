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
 * types the model's answer and routes doubtful values to a person, a test process for design-time
 * extraction and a starter process that uses a published template. The runtime is our own connector
 * (job type below, services/leo-idp-connector) with the OpenAI-compatible secrets that Hub's IDP
 * already uses, so the hub holds no LLM key.
 */
@Component
public class TemplateGenerator {

  /** Our connector. Templates published before it used io.camunda:idp-unstructured-connector-template:1. */
  public static final String CONNECTOR_TYPE = "leo:idp-extract:1";
  public static final String SECRET_ENDPOINT = "{{secrets.IDP_OPENAI_COMPATIBLE_ENDPOINT}}";
  public static final String SECRET_HEADERS = "{{secrets.IDP_OPENAI_COMPATIBLE_HEADERS}}";
  public static final String TEST_PROCESS_ID = "leo-idp-extract-test";
  public static final Pattern FIELD_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,79}");
  /** Connector failures become this BPMN error, with the message as a variable (Zeebe has no errorMessageVariable). */
  public static final String ERROR_EXPRESSION =
      "=if error = null then null else bpmnError(\"EXTRACTION_FAILED\", error.message, {extractionError: error.message, extractionErrorCode: error.code})";

  private final ObjectMapper json;

  public TemplateGenerator(ObjectMapper json) {
    this.json = json;
  }

  // ---- FEEL ----------------------------------------------------------------------------------

  /** The connector's {@code fields} input as a FEEL list: name, type, prompt (as the user wrote it) and required. */
  public String fieldsFeel(List<Field> fields) {
    return "=" + fieldsJson(fields);
  }

  public String fieldsJson(List<Field> fields) {
    ArrayNode items = json.createArrayNode();
    for (Field f : fields) {
      ObjectNode item = items.addObject().put("name", f.name).put("type", f.type.name()).put("prompt", f.prompt.strip()).put("required", f.required);
      // Rules are sent only when set, so a field without rules is the same JSON as before they existed.
      if (f.pattern != null && !f.pattern.isBlank()) item.put("pattern", f.pattern);
      if (!f.allowed().isEmpty()) {
        ArrayNode allowed = item.putArray("allowedValues");
        f.allowed().forEach(allowed::add);
      }
    }
    return items.toString();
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

  /** FEEL condition that is true when the (typed) value of a STRING field breaks its regex or allowed values; mirrors {@link ResultNormalizer#invalid}. */
  static String invalidFeel(Field f) {
    String v = "get value(extractedData, " + feelString(f.name) + ")";
    List<String> checks = new java.util.ArrayList<>();
    if (f.pattern != null && !f.pattern.isBlank()) checks.add("not(matches(v, " + feelString(f.pattern) + "))");
    if (!f.allowed().isEmpty()) {
      String list = f.allowed().stream().map(a -> feelString(a.toLowerCase(Locale.ROOT))).collect(Collectors.joining(", "));
      checks.add("not(list contains([" + list + "], lower case(v)))");
    }
    return "{v: " + v + ", bad: v != null and v instance of string and (" + String.join(" or ", checks) + ")}.bad";
  }

  /**
   * Result expression of the published template: typed values in {@code extractedData}; names of
   * required fields that came back empty in {@code extractionMissingFields}; names of values the model
   * was not sure about (token probability below the threshold) or whose quote is not in the document in
   * {@code extractionLowConfidenceFields}; the connector's per-field evidence in {@code extractionDetails}.
   */
  public String resultExpression(List<Field> fields, double threshold) {
    String data = fields.stream().map(f -> f.name + ": " + fieldFeel(f)).collect(Collectors.joining(",\n    "));
    String required = fields.stream().filter(f -> f.required).map(f -> feelString(f.name)).collect(Collectors.joining(", "));
    String all = fields.stream().map(f -> feelString(f.name)).collect(Collectors.joining(", "));
    String t = java.math.BigDecimal.valueOf(threshold).toPlainString();
    return "={\n  extractedData: {\n    " + data + "\n  },\n"
        // parentheses matter: "[for ...]" would be a list literal holding the loop's list, and the filter would not apply
        + "  extractionMissingFields: (for n in [" + required + "] return if get value(extractedData, n) = null then n else null)[item != null],\n"
        + "  extractionLowConfidenceFields: (for n in [" + all + "] return {d: get value(fieldDetails, n), v: get value(extractedData, n),"
        + " low: v != null and d != null and ((d.confidence != null and d.confidence < " + t + ") or d.grounded = false),"
        + " r: if low then n else null}.r)[item != null],\n"
        + "  extractionInvalidFields: " + invalidFieldsFeel(fields) + ",\n"
        + "  extractionDetails: fieldDetails,\n"
        + "  extractionMetadata: metadata\n}";
  }

  static String invalidFieldsFeel(List<Field> fields) {
    List<Field> ruled = fields.stream().filter(Field::hasRules).toList();
    if (ruled.isEmpty()) return "[]";
    return "([" + ruled.stream().map(f -> "if " + invalidFeel(f) + " then " + feelString(f.name) + " else null").collect(Collectors.joining(", "))
        + "])[item != null]";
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
    double threshold = p.confidenceThreshold;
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
    hidden(props, fieldsFeel(p.fields), input("fields"));
    hidden(props, p.modelId, input("model"));
    ObjectNode doc = props.addObject();
    doc.put("label", "Document").put("description", "FEEL expression returning a Camunda document reference")
        .put("group", "input").put("type", "Text").put("feel", "required").put("value", "=document");
    doc.set("binding", input("document"));
    doc.putObject("constraints").put("notEmpty", true);
    hidden(props, p.extractorType, input("extractor"));
    hidden(props, SECRET_ENDPOINT, input("endpoint"));
    hidden(props, SECRET_HEADERS, input("headers"));
    hidden(props, java.math.BigDecimal.valueOf(threshold).toPlainString(), header("leoConfidenceThreshold"));
    // which template and version the job runs, for the connector's metrics (failures, tokens, cost per template)
    hidden(props, templateId(p), header("leoTemplateId"));
    hidden(props, String.valueOf(version), header("leoTemplateVersion"));

    ObjectNode result = props.addObject();
    result.put("label", "Result expression").put("group", "output").put("type", "Text").put("feel", "required")
        .put("description", "Typed values in extractedData; extractionMissingFields and extractionLowConfidenceFields say what a person must check")
        .put("value", resultExpression(p.fields, threshold));
    result.set("binding", header("resultExpression"));
    ObjectNode error = props.addObject();
    error.put("label", "Error expression").put("group", "error").put("type", "Text").put("feel", "required")
        .put("description", "Connector failures become BPMN error EXTRACTION_FAILED with variables extractionError (message) and extractionErrorCode (PDF_UNREADABLE, NO_TEXT_LAYER, UNSUPPORTED_DOCUMENT, OPENAI_ERROR, ...)")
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
              <zeebe:input source="=fields" target="fields" />
              <zeebe:input source="=modelId" target="model" />
              <zeebe:input source="=document" target="document" />
              <zeebe:input source="=extractorType" target="extractor" />
              <zeebe:input source="%s" target="endpoint" />
              <zeebe:input source="%s" target="headers" />
            </zeebe:ioMapping>
            <zeebe:taskHeaders>
              <zeebe:header key="resultExpression" value="={extractedFields: extractedFields, fieldDetails: fieldDetails, extractionMetadata: metadata}" />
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
              <bpmn:extensionElements><zeebe:ioMapping><zeebe:output source="=extractionError" target="extractionError" /><zeebe:output source="=extractionErrorCode" target="extractionErrorCode" /></zeebe:ioMapping></bpmn:extensionElements>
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

  /** Shapes of a generated process. */
  public enum Layout { MINIMAL, REVIEW }

  public String starterProcessXml(TemplateVersion tv, Project p, String processId, String processName) {
    return starterProcessXml(tv, p, processId, processName, Layout.REVIEW);
  }

  /**
   * A new process that applies a published template version. The extract task carries exactly what the template
   * sets, and zeebe:modelerTemplate so Hub/Modeler show it as applied.
   * <ul>
   *   <li>MINIMAL: one task. Extract, then "Invoice data ready" when nothing is flagged, otherwise "Needs a check";
   *       a failed extraction ends in "Extraction failed". The place to extend is the flow F_Complete: insert the next
   *       step (an RPA posting, a service call) before End_Extracted and read extractedData.*.</li>
   *   <li>REVIEW: flagged and failed documents go to a "Review extraction" user task (candidate group reviewers).</li>
   * </ul>
   */
  public String starterProcessXml(TemplateVersion tv, Project p, String processId, String processName, Layout layout) {
    String task = """
        <bpmn:serviceTask id="Task_Extract" name="%s" zeebe:modelerTemplate="%s" zeebe:modelerTemplateVersion="%d">
          <bpmn:extensionElements>
            <zeebe:taskDefinition type="%s" retries="3" />
            <zeebe:ioMapping>
              <zeebe:input source="%s" target="fields" />
              <zeebe:input source="%s" target="model" />
              <zeebe:input source="=document" target="document" />
              <zeebe:input source="%s" target="extractor" />
              <zeebe:input source="%s" target="endpoint" />
              <zeebe:input source="%s" target="headers" />
            </zeebe:ioMapping>
            <zeebe:taskHeaders>
              <zeebe:header key="leoConfidenceThreshold" value="%s" />
              <zeebe:header key="leoTemplateId" value="%s" />
              <zeebe:header key="leoTemplateVersion" value="%d" />
              <zeebe:header key="resultExpression" value="%s" />
              <zeebe:header key="errorExpression" value="%s" />
              <zeebe:header key="retryBackoff" value="PT5S" />
            </zeebe:taskHeaders>
          </bpmn:extensionElements>
          <bpmn:incoming>F_Start</bpmn:incoming>
          <bpmn:outgoing>F_ToGateway</bpmn:outgoing>
        </bpmn:serviceTask>""".formatted(
        xmlAttr("Extract: " + p.name), xmlAttr(tv.templateId), tv.version, CONNECTOR_TYPE,
        xmlAttr(fieldsFeel(p.fields)), xmlAttr(p.modelId), xmlAttr(p.extractorType), SECRET_ENDPOINT, SECRET_HEADERS,
        java.math.BigDecimal.valueOf(p.confidenceThreshold).toPlainString(), xmlAttr(tv.templateId), tv.version,
        xmlAttr(resultExpression(p.fields, p.confidenceThreshold)), xmlAttr(ERROR_EXPRESSION));
    return layout == Layout.MINIMAL ? minimalProcess(tv, processId, processName, task) : reviewProcess(tv, processId, processName, task);
  }

  private static final String DEFINITIONS = """
        <?xml version="1.0" encoding="UTF-8"?>
        <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
            xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
            xmlns:zeebe="http://camunda.org/schema/zeebe/1.0" xmlns:modeler="http://camunda.org/schema/modeler/1.0"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" id="Defs_%s" targetNamespace="http://leo6103.com/idp"
            exporter="leo-idp-hub" exporterVersion="0.1" modeler:executionPlatform="Camunda Cloud" modeler:executionPlatformVersion="8.10.0">
          <bpmn:error id="Err_Extraction" name="Extraction failed" errorCode="EXTRACTION_FAILED" />
        """;

  private static final String COMPLETE = "=count(extractionMissingFields) = 0 and count(extractionLowConfidenceFields) = 0 and count(extractionInvalidFields) = 0";

  private String minimalProcess(TemplateVersion tv, String processId, String processName, String task) {
    return DEFINITIONS.formatted(processId) + """
          <bpmn:process id="%s" name="%s" isExecutable="true">
            <bpmn:documentation>Generated by leo-idp-hub from template %s v%d (minimal). Typed values are in extractedData; to extend, insert the next step on flow F_Complete, before End_Extracted.</bpmn:documentation>
            <bpmn:startEvent id="Start" name="Document received"><bpmn:outgoing>F_Start</bpmn:outgoing></bpmn:startEvent>
            %s
            <bpmn:boundaryEvent id="Boundary_Failed" name="Extraction failed" attachedToRef="Task_Extract">
              <bpmn:extensionElements><zeebe:ioMapping><zeebe:output source="=extractionError" target="extractionError" /><zeebe:output source="=extractionErrorCode" target="extractionErrorCode" /></zeebe:ioMapping></bpmn:extensionElements>
              <bpmn:outgoing>F_Failed</bpmn:outgoing>
              <bpmn:errorEventDefinition errorRef="Err_Extraction" />
            </bpmn:boundaryEvent>
            <bpmn:exclusiveGateway id="Gw_Complete" name="Ready?" default="F_Incomplete">
              <bpmn:incoming>F_ToGateway</bpmn:incoming><bpmn:outgoing>F_Complete</bpmn:outgoing><bpmn:outgoing>F_Incomplete</bpmn:outgoing>
            </bpmn:exclusiveGateway>
            <bpmn:endEvent id="End_Extracted" name="Data ready"><bpmn:incoming>F_Complete</bpmn:incoming></bpmn:endEvent>
            <bpmn:endEvent id="End_NeedsCheck" name="Needs a check"><bpmn:incoming>F_Incomplete</bpmn:incoming></bpmn:endEvent>
            <bpmn:endEvent id="End_Failed" name="Extraction failed"><bpmn:incoming>F_Failed</bpmn:incoming></bpmn:endEvent>
            <bpmn:sequenceFlow id="F_Start" sourceRef="Start" targetRef="Task_Extract" />
            <bpmn:sequenceFlow id="F_ToGateway" sourceRef="Task_Extract" targetRef="Gw_Complete" />
            <bpmn:sequenceFlow id="F_Complete" name="yes" sourceRef="Gw_Complete" targetRef="End_Extracted">
              <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression">%s</bpmn:conditionExpression>
            </bpmn:sequenceFlow>
            <bpmn:sequenceFlow id="F_Incomplete" name="no" sourceRef="Gw_Complete" targetRef="End_NeedsCheck" />
            <bpmn:sequenceFlow id="F_Failed" sourceRef="Boundary_Failed" targetRef="End_Failed" />
          </bpmn:process>
          <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="P" bpmnElement="%s">
            <bpmndi:BPMNShape id="Start_di" bpmnElement="Start"><dc:Bounds x="152" y="102" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="125" y="145" width="90" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Task_Extract_di" bpmnElement="Task_Extract"><dc:Bounds x="240" y="80" width="100" height="80" /></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Boundary_Failed_di" bpmnElement="Boundary_Failed"><dc:Bounds x="272" y="142" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="200" y="185" width="84" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="Gw_Complete_di" bpmnElement="Gw_Complete" isMarkerVisible="true"><dc:Bounds x="395" y="95" width="50" height="50" /><bpmndi:BPMNLabel><dc:Bounds x="400" y="65" width="40" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Extracted_di" bpmnElement="End_Extracted"><dc:Bounds x="512" y="102" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="500" y="145" width="60" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_NeedsCheck_di" bpmnElement="End_NeedsCheck"><dc:Bounds x="512" y="202" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="492" y="245" width="76" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNShape id="End_Failed_di" bpmnElement="End_Failed"><dc:Bounds x="272" y="252" width="36" height="36" /><bpmndi:BPMNLabel><dc:Bounds x="246" y="295" width="88" height="14" /></bpmndi:BPMNLabel></bpmndi:BPMNShape>
            <bpmndi:BPMNEdge id="F_Start_di" bpmnElement="F_Start"><di:waypoint x="188" y="120" /><di:waypoint x="240" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_ToGateway_di" bpmnElement="F_ToGateway"><di:waypoint x="340" y="120" /><di:waypoint x="395" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Complete_di" bpmnElement="F_Complete"><di:waypoint x="445" y="120" /><di:waypoint x="512" y="120" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Incomplete_di" bpmnElement="F_Incomplete"><di:waypoint x="420" y="145" /><di:waypoint x="420" y="220" /><di:waypoint x="512" y="220" /></bpmndi:BPMNEdge>
            <bpmndi:BPMNEdge id="F_Failed_di" bpmnElement="F_Failed"><di:waypoint x="290" y="178" /><di:waypoint x="290" y="252" /></bpmndi:BPMNEdge>
          </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
        </bpmn:definitions>
        """.formatted(processId, xmlAttr(processName), xmlText(tv.templateId), tv.version, task, COMPLETE, processId);
  }

  private String reviewProcess(TemplateVersion tv, String processId, String processName, String task) {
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
              <bpmn:extensionElements><zeebe:ioMapping><zeebe:output source="=extractionError" target="extractionError" /><zeebe:output source="=extractionErrorCode" target="extractionErrorCode" /></zeebe:ioMapping></bpmn:extensionElements>
              <bpmn:outgoing>F_Failed</bpmn:outgoing>
              <bpmn:errorEventDefinition errorRef="Err_Extraction" />
            </bpmn:boundaryEvent>
            <bpmn:exclusiveGateway id="Gw_Complete" name="Complete and sure?" default="F_Incomplete">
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
              <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression">=count(extractionMissingFields) = 0 and count(extractionLowConfidenceFields) = 0 and count(extractionInvalidFields) = 0</bpmn:conditionExpression>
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
