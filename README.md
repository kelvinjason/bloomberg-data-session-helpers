# Bloomberg DATA session and discovery helpers

Spring Boot-friendly helpers for:

- keeping a Bloomberg DATA session alive via `/eapweb/authState/refresh/`
- searching instrument tickers via Security Discovery autocomplete
- querying Discovery Agent and returning compact equity Common Stock results

No cookies or secrets are included. Configure `blp.session.cookie-file` or set
`BLP_COOKIE_FILE` to a local file containing:

```text
node-session=<your current node-session value>
```

Example configuration is in `src/main/resources/application-blp-session.yml`.

Use from Spring:

```java
List<BlpTickerSearchClient.SecuritySuggestion> tickers =
        tickerSearchClient.searchEquity(null, "HSBC", 10);

List<BlpDiscoveryAgentClient.EquityResult> equities =
        discoveryAgentClient.queryEquities("HSBC", 3);
```
