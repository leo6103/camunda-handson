*** Settings ***
Documentation       Post an approved supplier invoice into ACME Finance 2003, a legacy web ERP with
...                 no API: sign on, open screen AP-102, type the header, press Post, read back the
...                 document number. A refusal by the ERP (duplicate, over the signing limit, ...)
...                 becomes BPMN error ERP_REJECTED with the ERP's own message.
...                 Process variables arrive as Robot variables (supplier, invoiceNumber, ...);
...                 the ERP address and credentials come from the worker's environment.
Library             Camunda
Library             Camunda.Browser.Selenium
Task Teardown       Close All Browsers

*** Variables ***
${ERP_URL}          %{LEGACY_ERP_URL}
${SHOT}             ${OUTPUT_DIR}${/}erp-screen.png

*** Tasks ***
Post invoice to legacy ERP
    Open Available Browser    ${ERP_URL}/login    browser_selection=Chrome    headless=${True}
    ...    options=add_argument("--no-sandbox");add_argument("--disable-dev-shm-usage")
    Input Text        id:username    %{LEGACY_ERP_USER}
    Input Password    id:password    %{LEGACY_ERP_PASSWORD}
    Click Button      id:login
    Wait Until Page Contains Element    id:new-invoice    timeout=20s
    Click Link        id:new-invoice
    Wait Until Page Contains Element    id:supplier    timeout=20s
    ${amount}=        Convert To String    ${totalAmount}
    Input Text        id:supplier         ${supplier}
    Input Text        id:invoiceNumber    ${invoiceNumber}
    Input Text        id:purchaseOrder    ${purchaseOrder}
    Input Text        id:amount           ${amount}
    Select From List By Label    id:currency    ${currency}
    Click Button      id:save
    Wait Until Page Contains Element    css:#doc-number, #error    timeout=20s
    Capture Page Screenshot    ${SHOT}
    # Evidence of what the ERP showed. A BPMN error drops output variables, so the error carries it too.
    ${uploaded}=      Upload Documents    ${SHOT}
    ${first}=         Evaluate    $uploaded[0] if isinstance($uploaded, list) else $uploaded
    # The RPA library writes metadata.processInstanceKey as a number; Operate's document schema wants a
    # string (or null) and silently ignores the reference otherwise. Normalise it so Operate can preview.
    ${shot}=          Evaluate    {**$first, "metadata": {**$first["metadata"], "processInstanceKey": None if $first["metadata"].get("processInstanceKey") is None else str($first["metadata"]["processInstanceKey"])}}
    Set Output Variable    erpScreenshot    ${shot}
    ${refused}=       Run Keyword And Return Status    Page Should Contain Element    id:error
    IF    ${refused}
        ${message}=    Get Text    id:error
        ${vars}=       Create Dictionary    erpError=${message}    erpScreenshot=${shot}
        Throw BPMN Error    ERP_REJECTED    ${message}    ${vars}
    END
    ${doc}=           Get Text    id:doc-number
    Set Output Variable    erpDocumentId    ${doc}
    Set Output Variable    outcome    POSTED
