# Display currency and dates

In **Settings**, open **Appearance**. Choose **MM/DD** (default) or **DD/MM** for usage dates and a 12-hour (default) or 24-hour clock for quota resets. The weekday stays visible in hold labels.

**Display currency** defaults to USD. The app converts usage costs for display only. Original prices, billing units, spend limits and decisions to hold an agent do not change.

When a conversion is needed, the phone requests the [European Central Bank daily reference rates](https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml). It sends no account details, usage data or currency selection. Each rate is quoted against the euro. To convert, the app divides the destination rate by the source rate from the same table.

The app checks hourly while open and retries after 15 minutes on failure. The date after **ECB** is the rate date. For example, **Est. EUR 8.00 · ECB Tue 12/29** means the app used the December 29 table. A date may precede today on weekends and holidays.

When the lookup fails or a rate is missing, enter the fallback amount for one unit of the named source currency. For example, if one USD buys 0.92 EUR, enter **0.92** under **EUR per 1 USD**. The setting applies only to that pair. Clear it to forget it. A successful lookup takes priority.

A fallback conversion says **Est. EUR 9.20 · manual**. Without a manual rate, the app can show **cached ECB** and the rate date for a table up to seven days old. Without either rate, it shows the original amount and currency.
