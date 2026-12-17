# ZAP by Checkmarx Scanning Report

ZAP by [Checkmarx](https://checkmarx.com/).


## Summary of Alerts

| Risk Level | Number of Alerts |
| --- | --- |
| High | 2 |
| Medium | 1 |
| Low | 1 |
| Informational | 3 |




## Insights

| Level | Reason | Site | Description | Statistic |
| --- | --- | --- | --- | --- |
| Low | Warning |  | ZAP errors logged - see the zap.log file for details | 1    |
| Low | Warning |  | ZAP warnings logged - see the zap.log file for details | 6    |
| Low | Exceeded High | https://172.30.0.11:8443 | Percentage of responses with status code 4xx | 86 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of responses with status code 2xx | 13 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with content type application/json | 39 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with content type application/problem+json | 57 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with content type text/csv | 1 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with method DELETE | 2 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with method GET | 50 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with method PATCH | 2 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with method POST | 37 % |
| Info | Informational | https://172.30.0.11:8443 | Percentage of endpoints with method PUT | 7 % |
| Info | Informational | https://172.30.0.11:8443 | Count of total endpoints | 246    |
| Info | Informational | https://172.30.0.11:8443 | Percentage of slow responses | 1 % |




## Alerts

| Name | Risk Level | Number of Instances |
| --- | --- | --- |
| Cross Site Scripting (Persistent) | High | 3 |
| SQL Injection | High | 1 |
| Buffer Overflow | Medium | 2 |
| Cross Site Scripting Weakness (Persistent in JSON Response) | Low | 1 |
| Authentication Request Identified | Informational | 1 |
| Information Disclosure - Suspicious Comments | Informational | 2 |
| User Agent Fuzzer | Informational | Systemic |




## Alert Detail



### [ Cross Site Scripting (Persistent) ](https://www.zaproxy.org/docs/alerts/40014/)



##### High (Low)

### Description

Cross-site Scripting (XSS) is an attack technique that involves echoing attacker-supplied code into a user's browser instance. A browser instance can be a standard web browser client, or a browser object embedded in a software product such as the browser within WinAmp, an RSS reader, or an email client. The code itself is usually written in HTML/JavaScript, but may also extend to VBScript, ActiveX, Java, Flash, or any other browser-supported technology.
When an attacker gets a user's browser to execute his/her code, the code will run within the security context (or zone) of the hosting web site. With this level of privilege, the code has the ability to read, modify and transmit any sensitive data accessible by the browser. A Cross-site Scripted user could have his/her account hijacked (cookie theft), their browser redirected to another location, or possibly shown fraudulent content delivered by the web site they are visiting. Cross-site Scripting attacks essentially compromise the trust relationship between a user and the web site. Applications utilizing browser object instances which load content from the file system may execute code under the local machine zone allowing for system compromise.

There are three types of Cross-site Scripting attacks: non-persistent, persistent and DOM-based.
Non-persistent attacks and DOM-based attacks require a user to either visit a specially crafted link laced with malicious code, or visit a malicious web page containing a web form, which when posted to the vulnerable site, will mount the attack. Using a malicious form will oftentimes take place when the vulnerable resource only accepts HTTP POST requests. In such a case, the form can be submitted automatically, without the victim's knowledge (e.g. by using JavaScript). Upon clicking on the malicious link or submitting the malicious form, the XSS payload will get echoed back and will get interpreted by the user's browser and execute. Another technique to send almost arbitrary requests (GET and POST) is by using an embedded client, such as Adobe Flash.
Persistent attacks occur when the malicious code is submitted to a web site where it's stored for a period of time. Examples of an attacker's favorite targets often include message board posts, web mail messages, and web chat software. The unsuspecting user is not required to interact with any additional site/link (e.g. an attacker site or a malicious link sent via email), just simply view the web page containing the code.

* URL: https://172.30.0.11:8443/api/v1/admin/audit/export%3FactorId=&projectId=&eventType=&from=&to=
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/audit/export (actorId,eventType,from,projectId,to)`
  * Method: `GET`
  * Parameter: `maxOutputTokens`
  * Attack: `<script>alert(1);</script>`
  * Evidence: `<script>alert(1);</script>`
  * Other Info: `Raised with LOW confidence as the Content-Type is not HTML.`
* URL: https://172.30.0.11:8443/api/v1/admin/audit/export%3FactorId=&projectId=&eventType=&from=&to=
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/audit/export (actorId,eventType,from,projectId,to)`
  * Method: `GET`
  * Parameter: `providerMode`
  * Attack: `<script>alert(1);</script>`
  * Evidence: `<script>alert(1);</script>`
  * Other Info: `Raised with LOW confidence as the Content-Type is not HTML.`
* URL: https://172.30.0.11:8443/api/v1/admin/audit/export%3FactorId=&projectId=&eventType=&from=&to=
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/audit/export (actorId,eventType,from,projectId,to)`
  * Method: `GET`
  * Parameter: `reason`
  * Attack: `<script>alert(1);</script>`
  * Evidence: `<script>alert(1);</script>`
  * Other Info: `Raised with LOW confidence as the Content-Type is not HTML.`


Instances: 3

### Solution

Phase: Architecture and Design
Use a vetted library or framework that does not allow this weakness to occur or provides constructs that make this weakness easier to avoid.
Examples of libraries and frameworks that make it easier to generate properly encoded output include Microsoft's Anti-XSS library, the OWASP ESAPI Encoding module, and Apache Wicket.

Phases: Implementation; Architecture and Design
Understand the context in which your data will be used and the encoding that will be expected. This is especially important when transmitting data between different components, or when generating outputs that can contain multiple encodings at the same time, such as web pages or multi-part mail messages. Study all expected communication protocols and data representations to determine the required encoding strategies.
For any data that will be output to another web page, especially any data that was received from external inputs, use the appropriate encoding on all non-alphanumeric characters.
Consult the XSS Prevention Cheat Sheet for more details on the types of encoding and escaping that are needed.

Phase: Architecture and Design
For any security checks that are performed on the client side, ensure that these checks are duplicated on the server side, in order to avoid CWE-602. Attackers can bypass the client-side checks by modifying values after the checks have been performed, or by changing the client to remove the client-side checks entirely. Then, these modified values would be submitted to the server.

If available, use structured mechanisms that automatically enforce the separation between data and code. These mechanisms may be able to provide the relevant quoting, encoding, and validation automatically, instead of relying on the developer to provide this capability at every point where output is generated.

Phase: Implementation
For every web page that is generated, use and specify a character encoding such as ISO-8859-1 or UTF-8. When an encoding is not specified, the web browser may choose a different encoding by guessing which encoding is actually being used by the web page. This can cause the web browser to treat certain sequences as special, opening up the client to subtle XSS attacks. See CWE-116 for more mitigations related to encoding/escaping.

To help mitigate XSS attacks against the user's session cookie, set the session cookie to be HttpOnly. In browsers that support the HttpOnly feature (such as more recent versions of Internet Explorer and Firefox), this attribute can prevent the user's session cookie from being accessible to malicious client-side scripts that use document.cookie. This is not a complete solution, since HttpOnly is not supported by all browsers. More importantly, XMLHTTPRequest and other powerful browser technologies provide read access to HTTP headers, including the Set-Cookie header in which the HttpOnly flag is set.

Assume all input is malicious. Use an "accept known good" input validation strategy, i.e., use an allow list of acceptable inputs that strictly conform to specifications. Reject any input that does not strictly conform to specifications, or transform it into something that does. Do not rely exclusively on looking for malicious or malformed inputs (i.e., do not rely on a deny list). However, deny lists can be useful for detecting potential attacks or determining which inputs are so malformed that they should be rejected outright.

When performing input validation, consider all potentially relevant properties, including length, type of input, the full range of acceptable values, missing or extra inputs, syntax, consistency across related fields, and conformance to business rules. As an example of business rule logic, "boat" may be syntactically valid because it only contains alphanumeric characters, but it is not valid if you are expecting colors such as "red" or "blue."

Ensure that you perform input validation at well-defined interfaces within the application. This will help protect the application even if a component is reused or moved elsewhere.
	

### Reference


* [ https://owasp.org/www-community/attacks/xss/ ](https://owasp.org/www-community/attacks/xss/)
* [ https://cwe.mitre.org/data/definitions/79.html ](https://cwe.mitre.org/data/definitions/79.html)


#### CWE Id: [ 79 ](https://cwe.mitre.org/data/definitions/79.html)


#### WASC Id: 8

#### Source ID: 1

### [ SQL Injection ](https://www.zaproxy.org/docs/alerts/40018/)



##### High (Medium)

### Description

SQL injection may be possible.

* URL: https://172.30.0.11:8443/api/v1/admin/users/01a20681-4eae-7f0b-816b-3dc624fdbffb/capabilities/DEVELOPER
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/users/01a20681-4eae-7f0b-816b-3dc624fdbffb/capabilities/DEVELOPER ()({reason})`
  * Method: `DELETE`
  * Parameter: `reason`
  * Attack: `John Doe AND 1=1 -- `
  * Evidence: ``
  * Other Info: `The page results were successfully manipulated using the boolean conditions [John Doe AND 1=1 -- ] and [John Doe AND 1=2 -- ]
The parameter value being modified was stripped from the HTML output for the purposes of the comparison.
Data was returned for the original parameter.
The vulnerability was detected by successfully restricting the data originally returned, by manipulating the parameter.`


Instances: 1

### Solution

Do not trust client side input, even if there is client side validation in place.
In general, type check all data on the server side.
If the application uses JDBC, use PreparedStatement or CallableStatement, with parameters passed by '?'
If the application uses ASP, use ADO Command Objects with strong type checking and parameterized queries.
If database Stored Procedures can be used, use them.
Do *not* concatenate strings into queries in the stored procedure, or use 'exec', 'exec immediate', or equivalent functionality!
Do not create dynamic SQL queries using simple string concatenation.
Escape all data received from the client.
Apply an 'allow list' of allowed characters, or a 'deny list' of disallowed characters in user input.
Apply the principle of least privilege by using the least privileged database user possible.
In particular, avoid using the 'sa' or 'db-owner' database users. This does not eliminate SQL injection, but minimizes its impact.
Grant the minimum database access that is necessary for the application.

### Reference


* [ https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html ](https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html)


#### CWE Id: [ 89 ](https://cwe.mitre.org/data/definitions/89.html)


#### WASC Id: 19

#### Source ID: 1

### [ Buffer Overflow ](https://www.zaproxy.org/docs/alerts/30001/)



##### Medium (Medium)

### Description

Buffer overflow errors are characterized by the overwriting of memory spaces of the background web process, which should have never been modified intentionally or unintentionally. Overwriting values of the IP (Instruction Pointer), BP (Base Pointer) and other registers causes exceptions, segmentation faults, and other process errors to occur. Usually these errors end execution of the application in an unexpected way.

* URL: https://172.30.0.11:8443/api/v1/admin/document-templates%3Fformat=format&documentType=documentType&note=note
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/document-templates (documentType,format,note)(multipart:file)`
  * Method: `POST`
  * Parameter: `file`
  * Attack: `WSqsOcvdvgLvOAsPrgFYCRsolaKKoZDiyngVMUImVymMxivbKDOEjCGpGfMGaUSvhdDSSRbyEOJjnZofNpKDFMZYNGBjwpqeRJEcoMHpbOShuuXhbykQFyMIHxNpsAecSnkxYHVErVwgVifIZTSbWERgngEcpnKNVRFLNGyTkIPBcHXhfsNeiXCAVGigRgvDwslwDqKIgUQcrVdcifHLtqOHTUDMmCmrKmfejExeSUCIqGgjUORLOFPfWYByPrWqmyGegdEuoaFWRCnjEKMKAdjTRfxFgJqwwFrljmuMteRIMJtqlXgfZGcHMgYmTLDVUfCYSONdjqrVVgZsWTEOZQMLkNkdvQGdKrAMYOEhhevGIbnDnSugrgTBFHCPhPkJAlXnLpbHCWIrmEZnASGXBJQHChtVTYVxCUpkkBWlyXlHPAGwsRFFcJawYewatlXSIfcSEYWRMguVYifdVjScbdPhYebOUUJiSSfvjhrQprvNWxPeGByPWtjhyWHkQmnDhdruvPtWKOHCyPRGfWsLwpPeDgamjqVrhWZQswPMckWbbNpfkIfuWoZoifXvPABPmVnUFoZMiUKICtuLaRTvaFpIpWXZcPKSkGwfQPBpSXEYjgyCVyvSKibufFfXpBxVBTKDgEFlxGYbAglWPnDYEoBsigPgRbBEUyDvLtSpktlxAZvvpbgnyOihuxkyavMcKfweJELySvBRJJsAPHRiZtHbwforFjhqbOxQJlaWDoyxcqSDORIcUxqoxsiEMprRKQwvqfuLPkSLLhxYxmXfPCQXvGpHqnOXMmSxROfKqxpSqlDaEBQcwrZViPjJjBYJAjyRSIvHOhfSOqbebJhCZJTNAggRprLfQjiWWGLVQDXMuZMsIKqVTXNyLhfTJWYPcZNJpNBIqFvIdWSFcOllgTVQJkAUtNONlQnfGYOTdiDUBwdSPNaJectmHSFhwckquOoKfVUiddbghGsihmAoDFgacgwPZoFEyAacCCTLabFVkwKwhGpwEmZXxPpZZmQfuiORCpMmeuQsqrXVGYAHMIJOwJWJsnfLydsVsriEoqUZjpEIksDMuKUAcbufwVOvlmXLHrerQnMaCVLbOZPFwALKbbZPPeqsPPZZVVxWAGLyBSsjHtqVKFVKkhyXsEsjucVnMGplQPIDZYnhsqDtFQIrTlIDqfvIssMafNyLSgCQZsEVVPpgWLLxylEesVgWLukEDGibPpnZVMsnjoOOiAlZhYdafWYkgAotOhjySnnUgfmVrQQLCBDLlkfyIqZKapZHBQEaNbxMLQsfEdUAPQfYBwObWWLjGjodBJssyQBeKxEJJtsQiGEiBtPdSQcNeOQsyTXNQPSVrUqHiAjxoLxjxZjokmLPgJlJXZPKUmXiaoxyIXSjDdpBiBCpmwShMlYmkiuwGrtrvNdgHEKLbafKetSpiIxLkTuyvrrDdEdovXTXmNdGJUocZSanfPTyMiYASJkMWgWoERsaMZSndayiNXbguxRLCClmQanfGbHbmrvoEGTnfqULyZMggwUFSilRgSxIgXZqwWsVyGTxHqVLJiSEXYlQWZqFdbMJUVCjJfgMYaRctrnDDONOWkyyBLvvgetqsrpMqJKkieaDuACGFCCWqZrhEOXWNXgaoHSYsYNqOcAGHbcpjYbocdTxwOwvSKHHcbHENIxlaPJtPpxwNqjlZOqFZcjdSuXqcVbjTfDkfZvRLNqXKYktewepBMwbrfPSrACVBmtKGrCCsoWNBkSJHNSrMgpPkwLQbaCWDfTvlOFSFkGJUyQaQspWWVmpbnAicWjVAjEGhgMbgghGuJvXycKlHuxVbwPnnVqoohLVmLuGHvPcHVhHoqibajwPlpReQxXChajGrJgnjrILikHfwWaaxnFsYkOUiTZRJWWUsdDvWlRSVWBCJruHKMqSdnVQjeRhQWXymquPoMAsGUttOcoJRvVsiPPtgtTLYkLUVdYiCBGpyPoRwiVjJrWjjBFYquWAGwDOtNSmQkwQJRFrNuOScUsaEjRBRyxLLvmgVAiLsgcwhIVEIhfcQksjYiQNNZIqnnCenpPtOpNbrjebjmkMDMMtAhJQUndZhYolEDBp`
  * Evidence: `Connection: close`
  * Other Info: `Potential Buffer Overflow. The script closed the connection and threw a 500 Internal Server Error.`
* URL: https://172.30.0.11:8443/api/v1/projects/01a2066d-bb7e-7133-8203-5436f8280999/documents%3FdocumentId=documentId
  * Node Name: `https://172.30.0.11:8443/api/v1/projects/01a2066d-bb7e-7133-8203-5436f8280999/documents (documentId)(multipart:file)`
  * Method: `POST`
  * Parameter: `file`
  * Attack: `XsEFGqPVtaipfmvoPeRDlfYRIXIbWegPbmkqWKCUfVHxPImoXJZZqrEAKDjfmVZhmPfEMcEfErZuMCkNcwOXZGKMXAlwTmsHIMgKVNFktThTDWhwOdeQMReyNdnArIEOouOLTCiDVmFObrcTFYPsebMTKVPMhCDbtmNxXubTPTAyIGoRaijkPWOBnqFpdqisaiySMPIoOkkSZGekWjdGFMEoQxXoZDrqQOXxKHSkyxBoijIJYsilfqYWNnJFyyOVCuaURrCApGFOQhkxfdjsXWbNrxoCwqnFlHJLsERpVSvTRBcQVwSlLvgIRtkucRyGIoLhsSBgYlhsbPQnZVGHATwRqqoPWQpTbmRJRLQlVfDdAYdslZgYhLWRrrphWAmhPtobejOtGHmYjSQQPoPCPAIapyyHhgCBZfWoEsGcrQcqhZqdTMyjOHmlimCwXKWGiKgXShlWahXQeyGuumvkMxOrteuijqXrvCOgxETAdQoJUQZpciSpJRsZcfTMyjTajxbxYqdAdqDpyQfTUFEOvVtcVCQhodJsGcNtpjtQJlghGirAbrokOnxoCghivlVtuXRueCdqDZovDRwwdWKnnJbATKHSvCHsjdwiQPowNCKvOcoXNGTxothOWYXerFWuLYUMYfVuHuBwpwsiGRcTelKuPhyVAuvUOEWISTkDjiFRXEFbamLoVRBwLsHXKDmagZPLLIlBgiGkDjriMPZmfCRHYUXZAHvsBLTogONaGmDkQexILEXNJFvCQpWuSkfQmGIYTmjHpvBhuACVGJBrxhHGKCkudCVVaQQNZmgBaSNHulRMXdWIKiwuuSwKoyemjjERxBJEUMUBLlkaaTgHCJFkRovZxnNbVmpahOfMKCZAulIEYhbVIGuCwqOCMWRrUkYaQNeQjtbFqjgCFUZCwosmqGlDNDkZBFhuiyHSPIrEkscUiUchFoNWlkpOJCeIMsyQwFGWRAnqZjavSvOOsWBCKjpSUseojuYFrHCGEBjmsOZTWGkEArZoqrAqIbtHLbmingBOWjjmpAfLXaUCkwZPNPvQjxcQlmbsbpaAWloJqSHSdlBCXDOgFZInLfuaWHeoNxITLChHiFvJZmsAFEWYBLgAtSYRKIRYKyVlWqTloVcHTRGxvTtRCjBTtXNSyhpolCowlSDAOfDNoqUKLdQgFXYlFVWqUvZLORkXnpaIPETrHLFUVvxoqRonQJYyujALGHpDoMhJXISQDcCDufSWjTUwHDJuMWkAeZmnSvexVuTVvgNojFPffgiImBWpUpXFeDrZgAvdeDlxLJktjABMWweaorDcuYfpxyLUaZsCUjuqrWPWRpFYiBElyZeQxiyxWbbjZTYumiNkKNWtlLCfCuQCWcVlFdmkHOCoIPGAsqyKILmgpRpufMaLjbSwBDEEgTWiqNAIFchBOrhDgxjgqBHjQAUyHXMVUTqInldWRkgqcvXllNjyHFPgCTHZhedWUvuVfPTJRRsNyDjGEluFfCmymeWlYEqAOsZWIGcnAqguCJJVsJNvXcqDgqNaNHnyoPXsdWqDsfCqYQtdLuutjxhMsjQtrjbKpmnvxSKFbTHUXQUYCZpdveRqLpYXQLrVXatcnerFSTLnAxImpfQrHqqAXZyokubaSYHSANNhvbcWcxbsopdtpQZqEEWswcPNEJAylmaPoPBKrMImcCsKSajZQmLIVNeISVhcKFIPnrWqDbXiVhowfaXeQnacKVHiWIvpLqfDEKDqaREybAFPFDyQDNaUYYuWoOYguGPlTjTDTRmZFuYlexWIsfBWfhPXRaxCyISBPFQRvOYfCKfVpORyCyywvcvKRsfDsoWxIBqpQaPBXUEwpQQAjmWMpGIvZYYnRxAUnfydJCkBrPZvTIFcBuTgDSmbhcmQgdGZdPwJDSConQrPkltkRimTQojQofvorKmehNxaboqaLXdVdkNVdkpbsgUJUkGDgIdVpHmeTJNeUIIwbGBCyaoZWtTtySljukHRAaoZZoBJUMmjSAxNZeyNsrcMbJMBeGDTxGYSuEBVoeQkVeTtEExpDJJldKcGfgNVMGRtFmnwuojLUVneDTFbeQrLlkqDhlKgmmkCSEpJ`
  * Evidence: `Connection: close`
  * Other Info: `Potential Buffer Overflow. The script closed the connection and threw a 500 Internal Server Error.`


Instances: 2

### Solution

Rewrite the background program using proper return length checking. This will require a recompile of the background executable.

### Reference


* [ https://owasp.org/www-community/attacks/Buffer_overflow_attack ](https://owasp.org/www-community/attacks/Buffer_overflow_attack)


#### CWE Id: [ 120 ](https://cwe.mitre.org/data/definitions/120.html)


#### WASC Id: 7

#### Source ID: 1

### [ Cross Site Scripting Weakness (Persistent in JSON Response) ](https://www.zaproxy.org/docs/alerts/40014/)



##### Low (Low)

### Description

A XSS attack was found in a JSON response, this might leave content consumers vulnerable to attack if they don't appropriately handle the data (response).

* URL: https://172.30.0.11:8443/api/v1/admin/disclosures
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/disclosures`
  * Method: `GET`
  * Parameter: `text`
  * Attack: `<script>alert(1);</script>`
  * Evidence: ``
  * Other Info: `Raised with LOW confidence as the Content-Type is not HTML.`


Instances: 1

### Solution

Phase: Architecture and Design
Use a vetted library or framework that does not allow this weakness to occur or provides constructs that make this weakness easier to avoid.
Examples of libraries and frameworks that make it easier to generate properly encoded output include Microsoft's Anti-XSS library, the OWASP ESAPI Encoding module, and Apache Wicket.

Phases: Implementation; Architecture and Design
Understand the context in which your data will be used and the encoding that will be expected. This is especially important when transmitting data between different components, or when generating outputs that can contain multiple encodings at the same time, such as web pages or multi-part mail messages. Study all expected communication protocols and data representations to determine the required encoding strategies.
For any data that will be output to another web page, especially any data that was received from external inputs, use the appropriate encoding on all non-alphanumeric characters.
Consult the XSS Prevention Cheat Sheet for more details on the types of encoding and escaping that are needed.

Phase: Architecture and Design
For any security checks that are performed on the client side, ensure that these checks are duplicated on the server side, in order to avoid CWE-602. Attackers can bypass the client-side checks by modifying values after the checks have been performed, or by changing the client to remove the client-side checks entirely. Then, these modified values would be submitted to the server.

If available, use structured mechanisms that automatically enforce the separation between data and code. These mechanisms may be able to provide the relevant quoting, encoding, and validation automatically, instead of relying on the developer to provide this capability at every point where output is generated.

Phase: Implementation
For every web page that is generated, use and specify a character encoding such as ISO-8859-1 or UTF-8. When an encoding is not specified, the web browser may choose a different encoding by guessing which encoding is actually being used by the web page. This can cause the web browser to treat certain sequences as special, opening up the client to subtle XSS attacks. See CWE-116 for more mitigations related to encoding/escaping.

To help mitigate XSS attacks against the user's session cookie, set the session cookie to be HttpOnly. In browsers that support the HttpOnly feature (such as more recent versions of Internet Explorer and Firefox), this attribute can prevent the user's session cookie from being accessible to malicious client-side scripts that use document.cookie. This is not a complete solution, since HttpOnly is not supported by all browsers. More importantly, XMLHTTPRequest and other powerful browser technologies provide read access to HTTP headers, including the Set-Cookie header in which the HttpOnly flag is set.

Assume all input is malicious. Use an "accept known good" input validation strategy, i.e., use an allow list of acceptable inputs that strictly conform to specifications. Reject any input that does not strictly conform to specifications, or transform it into something that does. Do not rely exclusively on looking for malicious or malformed inputs (i.e., do not rely on a deny list). However, deny lists can be useful for detecting potential attacks or determining which inputs are so malformed that they should be rejected outright.

When performing input validation, consider all potentially relevant properties, including length, type of input, the full range of acceptable values, missing or extra inputs, syntax, consistency across related fields, and conformance to business rules. As an example of business rule logic, "boat" may be syntactically valid because it only contains alphanumeric characters, but it is not valid if you are expecting colors such as "red" or "blue."

Ensure that you perform input validation at well-defined interfaces within the application. This will help protect the application even if a component is reused or moved elsewhere.
	

### Reference


* [ https://owasp.org/www-community/attacks/xss/ ](https://owasp.org/www-community/attacks/xss/)
* [ https://cwe.mitre.org/data/definitions/79.html ](https://cwe.mitre.org/data/definitions/79.html)


#### CWE Id: [ 79 ](https://cwe.mitre.org/data/definitions/79.html)


#### WASC Id: 8

#### Source ID: 1

### [ Authentication Request Identified ](https://www.zaproxy.org/docs/alerts/10111/)



##### Informational (Low)

### Description

The given request has been identified as an authentication request. The 'Other Info' field contains a set of key=value lines which identify any relevant fields. If the request is in a context which has an Authentication Method set to "Auto-Detect" then this rule will change the authentication to match the request identified.

* URL: https://172.30.0.11:8443/api/v1/setup
  * Node Name: `https://172.30.0.11:8443/api/v1/setup ()({displayName,email,password,token,username})`
  * Method: `POST`
  * Parameter: `email`
  * Attack: ``
  * Evidence: `password`
  * Other Info: `userParam=email
userValue=zaproxy@example.com
passwordParam=password`


Instances: 1

### Solution

This is an informational alert rather than a vulnerability and so there is nothing to fix.

### Reference


* [ https://www.zaproxy.org/docs/desktop/addons/authentication-helper/auth-req-id/ ](https://www.zaproxy.org/docs/desktop/addons/authentication-helper/auth-req-id/)



#### Source ID: 3

### [ Information Disclosure - Suspicious Comments ](https://www.zaproxy.org/docs/alerts/10027/)



##### Informational (Medium)

### Description

The response appears to contain suspicious comments which may help an attacker.

* URL: https://172.30.0.11:8443/api/v1/admin/audit/export%3FactorId=&projectId=&eventType=&from=&to=
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/audit/export (actorId,eventType,from,projectId,to)`
  * Method: `GET`
  * Parameter: ``
  * Attack: ``
  * Evidence: `USER`
  * Other Info: `The following pattern was used: \bUSER\b and was detected 3 times, the first in likely comment: "<!--"",""version"":414}"
"526","2026-11-23T03:37:49.377447Z","01a2066d-b2c7-7fcb-b482-16e65a158e1e","USER","DISCLOSURE_PUBLISHE", see evidence field for the suspicious comment/snippet.`
* URL: https://172.30.0.11:8443/api/v1/admin/disclosures
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/disclosures`
  * Method: `GET`
  * Parameter: ``
  * Attack: ``
  * Evidence: `select`
  * Other Info: `The following pattern was used: \bSELECT\b and was detected 5 times, the first in likely comment: "<!--","providerMode":"John Doe","publishedAt":"2026-11-23T03:37:49.466783Z"},{"version":419,"text":"system-property('xsl:vendor'", see evidence field for the suspicious comment/snippet.`


Instances: 2

### Solution

Remove all comments that return information that may help an attacker and fix any underlying problems they refer to.

### Reference



#### CWE Id: [ 615 ](https://cwe.mitre.org/data/definitions/615.html)


#### WASC Id: 13

#### Source ID: 3

### [ User Agent Fuzzer ](https://www.zaproxy.org/docs/alerts/10104/)



##### Informational (Medium)

### Description

Check for differences in response based on fuzzed User Agent (eg. mobile sites, access as a Search Engine Crawler). Compares the response statuscode and the hashcode of the response body with the original response.

* URL: https://172.30.0.11:8443/api/v1/admin/ai/budgets/PROJECT/01a20681-4eae-7f0b-816b-3dc624fdbffb
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/ai/budgets/PROJECT/01a20681-4eae-7f0b-816b-3dc624fdbffb`
  * Method: `DELETE`
  * Parameter: `Header User-Agent`
  * Attack: `Mozilla/4.0 (compatible; MSIE 8.0; Windows NT 6.1)`
  * Evidence: ``
  * Other Info: ``
* URL: https://172.30.0.11:8443/api/v1/admin/ai/agents/DEVELOPER/rollback
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/ai/agents/DEVELOPER/rollback`
  * Method: `POST`
  * Parameter: `Header User-Agent`
  * Attack: `Mozilla/4.0 (compatible; MSIE 8.0; Windows NT 6.1)`
  * Evidence: ``
  * Other Info: ``
* URL: https://172.30.0.11:8443/api/v1/admin/ai/agents/DEVELOPER/versions
  * Node Name: `https://172.30.0.11:8443/api/v1/admin/ai/agents/DEVELOPER/versions ()({activate,allowedTools,maxOutputTokens,maxSteps,modelId,notes,systemPrompt,turnTimeoutSeconds})`
  * Method: `POST`
  * Parameter: `Header User-Agent`
  * Attack: `Mozilla/4.0 (compatible; MSIE 8.0; Windows NT 6.1)`
  * Evidence: ``
  * Other Info: ``

Instances: Systemic


### Solution



### Reference


* [ https://owasp.org/wstg ](https://owasp.org/wstg)



#### Source ID: 1


