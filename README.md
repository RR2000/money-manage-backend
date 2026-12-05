# Money Manage - backend

Personal finance: the net worth, bank and broker movements imported from the banks' export files (or straight from
the bank), balances over time, investments, real estate, other assets and debts, fixed costs and a plan with its
projection.
This is the REST API (Spring Boot); the web app is in
[money-manage-app](https://github.com/RR2000/money-manage-app).

Demo: https://money.raoulrondinella.dev/demo - one click, no password and no sign-up: a sandbox of your own with a
made-up year of movements, two made-up funds, assets and a plan, gone after 24 hours. Or register with any username
and tick "sample data", or leave it empty and upload your own files. Every account sees only its own data.

## What it does

- **Bank movements**: upload of Revolut and Degiro CSV, Unicredit CSV, Intesa Sanpaolo XLSX
  (`POST /api/banks/transactions/{bank}/upload`, multipart field `multipartFile`). Every movement has an id of its
  own, also two of the same day with the same description; uploading the same file again adds nothing (movements are
  counted by account, moment and description: the ones already there are updated, only the extra ones added). Given today's balance of an
  account, the balance of every past day is rebuilt and kept per day
  (`POST /api/banks/transactions/accounts/{account}/balance`, body `{"amountToday": 1234.56}`).
- **Intesa Sanpaolo statements (PDF)**: the quarterly statements, one or many (`POST /api/imports/intesa/statements`,
  multipart `files`, `accountId` or `account` or `newAccount`, `salvadanaioAccount`, `dryRun`, default `true`). The
  three ways the bank has printed them are read: plain text, amounts as 1-bit images (read with the 13 shapes of the
  amount font, `intesa/amount-glyphs.txt`; a shape not named makes the line doubtful), a font of private codes (digits
  by shift, letters learned from the labels of the layout). Every quarter is checked first: the movements add up to the
  bank's totals, opening + credits - debits = closing, the opening is the closing of the quarter before; one that does
  not reconcile is listed with its doubtful lines and not imported. The others are merged like a Revolut statement
  (only the missing movements added); the XME Salvadanaio into its own account (default "Intesa Salvadanaio").
- **Pension fund statements (PDF)**: the yearly "Prospetto delle prestazioni pensionistiche - fase di accumulo" of an
  open pension fund (`POST /api/pension-funds/statements`, multipart `files`, optional `fundId`, `dryRun`, default
  `true`): the totals paid in by source, the value and units at the end of the year, every operation (own and employer
  contributions, TFR, fees, invested, unit value, units). Merge only: a year that is there is never changed, an
  operation that is there never added twice. The fund is the one asked for, the one named like the statement, or the
  only one; with none, the real import creates it. `GET /api/salary` then checks the payslips' TFR against what the
  fund received (`tfrCheck`), by year and month, the differences explained (timing, months not covered, months with no
  payslip, own and employer contributions and fees on top) and the rest shown as unexplained.
- **Degiro**: the two exports are read by column name, with Italian or English headers (and the German, Dutch,
  Spanish and French names of the same columns), commas or semicolons, decimal comma or dot. The account statement
  (Account.csv, bank upload `Degiro`) keeps the currency of every row: a dividend in USD stays in USD, nothing is
  converted. The transactions (Transactions.csv) keep the currency of the price and of the fee and the Order ID:
  the same file again, or the same executions exported in another language, add nothing (by Order ID; rows imported
  before it was read are found by moment, ISIN, quantity and price and get it), and two fills of one order in the
  same minute are two rows.
- **Broker**: Degiro transactions CSV (`POST /api/brokers/transactions/upload`), valued at the prices of each
  ISIN. Weekly prices, kept in the database, come from Alpha Vantage (`MONEY_PRICES_API_KEY`, free
  plan: 25 requests a day and one a second, counted and queued by the backend), with Yahoo Finance as last resort.
  The Alpha Vantage symbol of an ISIN is found once: listings from OpenFIGI (no key, kept for good for everybody),
  turned into symbols by exchange (London `.LON`, Amsterdam `.AMS`, XETRA `.DEX`...) and checked with one
  SYMBOL_SEARCH, preferring a listing in euro. Prices are asked only for an ISIN without prices or with prices older
  than a week, at most once a day per ISIN (also after a failure), all at once and for at most 3 s per request; a
  slower download ends in the background and the page shows what is there. An ISIN without prices is left out, not
  an error. On the investments page (`/api/instruments`) the symbol can be set by hand after a preview of its last
  price, a quote currency other than the euro is flagged (never converted), and prices can be imported from a CSV
  (`date,price` per line).
- **Open banking** (optional, only for the users listed in `MONEY_BANKING_USERS`): movements and balances straight
  from the bank through [Enable Banking](https://enablebanking.com) (an application in restricted mode, for its owner's
  own accounts). `GET /api/banking/aspsps?country=IT` lists the banks; `POST /api/banking/links` `{"aspsp","country"}`
  answers the bank's `url`, where the user gives the consent (as long as the bank allows, e.g. 180 days); the bank
  sends the browser back to `/api/banking/callback`, which redirects to `/banks?result=ok|error`. `GET /api/banking/links`
  shows links, accounts (masked IBAN, last balance) and errors as codes; `PUT /api/banking/accounts/{id}`
  `{"moneyAccount"}` picks the money account of a bank account (an existing one: from the day after its last movement;
  a new name: as far back as the bank goes); `POST /api/banking/sync` syncs now; `DELETE /api/banking/links/{id}`
  closes the consent (the movements stay). Syncs at 06:30 and 18:30 (Europe/Rome) from 5 days before the last booked
  movement; only booked movements, with the bank's id (or a hash of the movement when the bank gives none) so nothing
  arrives twice, matched to the rows already there from a file (same amount and currency, same day or one day
  apart; more rows than movements = ambiguous, counted, nothing added); the bank's balance rebuilds the balance history.
  A rate limit of the bank pauses the link for 6 hours; a consent about to end sends one mail 7 days before (if mail
  is on and the account has an email). Every movement says where it comes from (`source`: `FILE`, `MANUAL`, `BANK`).
- **Import by e-mail** (optional, one user: `MONEY_INBOUND_MAIL_USER`; off unless `MONEY_INBOUND_MAIL_SECRET`, at least
  32 characters, and `MONEY_INBOUND_MAIL_ADDRESS` are set too): the exports sent to the import address
  (money@raoulrondinella.dev) wait on the import page, nothing written. A Cloudflare Email Worker (`money-mail`, in the
  homelab repo) checks the mail and posts it to `POST /api/inbound-mail` (no login: `application/octet-stream`, a JSON
  line then the bytes of the attachments, signed with HMAC-SHA256 over the recipient, the envelope sender, From, the
  hash of Cloudflare's `Authentication-Results` and the hash of the body, headers `X-Money-Mail-Timestamp` and
  `X-Money-Mail-Signature`; refused out of 5 minutes or seen before). The backend checks again: the import address,
  DMARC `pass` with a From aligned (DKIM or SPF of the same domain), From among the authorised senders of the user
  (`GET|PUT /api/inbound-mail/settings` `{"senders","language","doneMail"}`; they start from
  `MONEY_INBOUND_MAIL_SENDERS`), only PDF, CSV and XLSX (name and content), at most 10 files, 10 MB each, 20 MB in all.
  Anything else is dropped without a reply. The files are kept in the user's schema for 7 days, then every file
  goes through `/detect` and the dry run of its kind and the sender gets a reply (Italian or English): files, kinds,
  accounts, new, already there, to look at, and the link to `/import`; no file money can import: nothing kept, a reply
  that says so. On the page (`GET /api/inbound-mail/imports`, a file's bytes with
  `GET /api/inbound-mail/imports/{mail}/files/{file}`) each file is checked and imported like an upload, with the
  endpoint of its kind; then `POST .../files/{file}/imported` `{"added"}` or `POST .../files/{file}/discard` (or
  `DELETE /api/inbound-mail/imports/{mail}`) deletes its bytes at once: only name, size and SHA-256 stay. Files not
  confirmed lose their bytes after 7 days (job every hour). When every file of a mail is done, a "done" mail (can be
  switched off). The log has counts and codes, never addresses, names of files or anything inside them.
- **Money accounts**: `GET /api/money-accounts` lists every account with its rows by source, first and last day,
  last balance and currency, and the `id` of its page (12 hex characters of the SHA-256 of the name: the name never
  goes in a URL). `GET /api/money-accounts/{id}` gives balance, this month's money in and out and whether a bank
  imports there; `GET /api/money-accounts/{id}/balances?from=` the balance at the end of each day;
  `POST /api/money-accounts/{id}/movements` `{"q","kind":"ALL|IN|OUT","uncategorized","offset","limit"}` the movements
  newest first, searched by words of the description or by amount (the search travels in the body), each with its
  category; `POST /api/money-accounts/movements` the same over every account (e.g. `{"uncategorized":true}`: the ones
  still without a category). `POST /api/money-accounts/delete`
  `{"name","confirm"}` deletes an account no bank imports into.
- **Overview**: `GET /api/net-worth?from=YYYY-MM-DD` gives the net worth on `from` (left out: the first day with
  data), at the end of every month after it and today, oldest first, each split in cash (the balance of every
  account on its last day with a balance until then), investments (the worth of the portfolio at its last price
  until then), real estate (the estimated value, from the purchase date on), other assets (the estimated value,
  from the day of the estimate on, or on every day when it has none) and debts (negative: what is left today, also on
  the days before, because the past of a debt is not rebuilt: a loan paid every month made the net worth of the past
  look a little better than it was); plus `today`, `before` (30 days ago, for the change) and how many accounts,
  properties, other assets, debts and instruments are in it. Only euro: anything in another currency is left out of
  the total, nothing is converted, and `excluded` says how many of each and which currencies. `GET /api/money-accounts/movements/latest?limit=8` gives the newest movements of every
  account (at most 50), each with its account and the `accountId` of its page.
- **Investments**: `GET /api/investments` gives every position (ISIN) with name, quantity, average cost (weighted
  average cost: a purchase adds quantity times price plus its fee, a sale takes out the average cost of what it sold
  and the rest is the realised gain), the cost of what is held (`invested`), the value at the last known price and its
  date, the gain in euro and as a share, the tax if it were sold today (26% of the gain, only when positive, position by
  position: an estimate) and the gain after it, its share of the portfolio and its target; the totals; the returns
  from the real trades: money-weighted (`xirr`, a year: purchases with their fees and sales net of them are the flows,
  today's value the last one), the simple gain on what was spent on purchases, and time-weighted (`twr` for the whole
  period and `twrYearly`: the months chained, modified Dietz inside each month, so it does not depend on when money was
  paid in); the allocation against the targets (percent of the portfolio now and wanted, and the gap in euro: positive
  = buy about that much); the history (from the first trade, the end of every month and today: value, money put in =
  purchases minus sales, value by ISIN). Only euro: a position traded or quoted in another currency, or without any
  price, is flagged (`excluded`: `CURRENCY`, `NO_PRICE`), not converted and left out of totals, returns, allocation
  and history. `GET /api/investments/targets` and `PUT /api/investments/targets` `{"targets":[{"isin","percent"}]}`
  read and replace the targets: an ISIN of the user at most once, 0 to 100 with at most two decimals (0: none),
  together at most 100 (the rest is "not assigned"); otherwise 400 `TARGET_RANGE`, `TARGET_SUM`, `UNKNOWN_ISIN`,
  `DUPLICATE_ISIN`.
- **Assets**: `GET /api/assets` gives the real estate, the other assets and the debts (largest first) and their
  totals today by currency (`totals`: euro first and always there, then the others; real estate, other assets, debts
  as a negative amount, and `net` = the three together; currencies are never added up or converted). Real estate counts
  from its purchase date on, as in the net worth. Every debt says how it ends (`payoff`): `END_DATE` (the date given),
  `ESTIMATE` (no date: from the monthly payment P and the yearly rate, n = ceil(-ln(1 - r B / P) / ln(1 + r)) months
  with r the monthly rate and B what is left, B / P without interest), `NEVER` (the payment does not cover the
  interest, or more than 100 years), `UNKNOWN` (no date, no payment), `PAID` (nothing left), with `expectedEnd` and
  `monthsLeft` (rounded up, negative when the end date has passed). Other assets: `POST /api/assets/others`,
  `PUT|DELETE /api/assets/others/{id}` with `{"name","kind","value","currency","valuedOn"}` (`kind`: `VEHICLE`, `GOLD`,
  `CASH` for money in another currency, `RECEIVABLE` for money lent, `OTHER`; `valuedOn`: the day of the estimate,
  optional, not in the future). Debts: `POST /api/assets/debts`, `PUT|DELETE /api/assets/debts/{id}` with
  `{"name","balance","currency","annualRate","monthlyPayment","endDate"}` (rate in percent, payment and end date
  optional). Real estate: see below. What is refused is a 400 with a code:
  `NAME_REQUIRED`, `NAME_TOO_LONG` (200), `TEXT_TOO_LONG` (300), `AMOUNT_REQUIRED`, `AMOUNT_RANGE` (amounts 0 or more,
  at most two decimals and a thousand billion), `CURRENCY` (an ISO 4217 code), `KIND`, `RATE_RANGE` (0 to 100, three
  decimals), `DATE_IN_FUTURE`, `DATE_RANGE` (1900 to 100 years ahead), `TOO_MANY` (500 of a type); an id that is not
  there is a 404. A property in the list has `currentEstimatedValue` (its value today), `ownedValue` (times the share
  owned: this goes in the totals) and `valueKind` (where the value comes from).
- **Taxes on realised gains**: `GET /api/taxes` gives the tax liabilities, the regime of every source of sales and the
  latent taxes. From the sales of 2026 on, at a source in the declarative regime (`DECLARATIVE`, the default: Degiro as
  `DEGIRO`, every crypto source; `ADMINISTERED`: the broker withholds the tax, nothing is owed), one liability per tax
  year and category (`SECURITIES`, `CRYPTO`): the gains and losses of that year netted (a simplification, see Taxes),
  times 26% for securities and, for crypto, 26% up to 2025 and 33% from 2026 (Legge 207/2024, art. 1, comma 24), due
  on 30 June of the next year (`dueDate`, the balance of the tax return). `state`: `ACCRUING` (the year is not over),
  `DUE`, `PAID`. Once the year is over it is closed by the F24 payment found among the movements: money out in euro
  within two months of the due date, in a category named "Tasse" (or "Taxes", "Imposte") or with "F24" in the
  description, of about the same amount (10%, at least 5 euro); one payment can close every liability due that day.
  `PUT /api/taxes/liabilities/{year}/{category}` `{"paid":true,"paidOn"}` closes it by hand (`{"paid":false}` keeps it
  open, no payment matched), `DELETE` the same address goes back to automatic (400 `TAX_YEAR`, `TAX_CATEGORY`,
  `TAX_PAID_ON`). `PUT /api/taxes/regimes/{source}` `{"regime"}` sets a regime (400 `TAX_SOURCE`, `TAX_REGIME`). The open
  liabilities are debts in the net worth (from the sale to the payment) and on the assets page (`taxes`); the net
  worth also gives `taxes`: the open ones, what they add up to (`owed`), the latent taxes (`latent`: 26% of the
  positive gain of each position, the crypto rate of this year on the unrealised crypto gain) and `netOfLatent` (the
  total less them, for information: they are not in the total).
- **Real estate and its value over time**: `GET|POST /api/realestate`, `GET|PUT|DELETE /api/realestate/{id}` with name,
  address, purchase date and price, monthly rent and expenses, currency and the cadastral data, all optional:
  `municipality`, `municipalityCode` (codice catastale, a letter and three digits), `cadastralSheet`, `cadastralParcel`,
  `cadastralSubunit` (foglio, particella, subalterno), `cadastralCategory` (e.g. `A/3`), `cadastralClass`,
  `cadastralRooms` (vani, in halves), `cadastralSurfaceM2` and `surfaceExclUncoveredM2`, `cadastralIncome` (rendita),
  `ownershipPercent` (the share owned, empty = all: the net worth and the totals count the value times the share),
  `floor` (text), `yearBuilt`. `currentEstimatedValue` is optional: given and different from today's value, it becomes a
  valuation of today; a new property needs it or a purchase price. Refused: `MUNICIPALITY_CODE`, `CADASTRAL_ID`,
  `CADASTRAL_CATEGORY`, `ROOMS_RANGE`, `SURFACE_RANGE`, `SHARE_RANGE`, `YEAR_RANGE`.
  - **The value of a day** is a step function (never interpolated) over these points: the purchase price on the
    purchase date (`PURCHASE`), the user's valuations (`MANUAL`, `POST /api/realestate/{id}/valuations`
    `{"valuedOn","value","note"}`, one per day, `DELETE .../valuations/{vid}`) and the estimate (`ESTIMATE`) on every day
    something it depends on changes. On one day a valuation wins over the purchase price, which wins over the estimate;
    a day takes the latest point on or before it, before the first point the first one; before the purchase date the
    property does not count. The net worth (`/api/net-worth`) and the assets use this value.
  - **The estimate** (an estimate, not an appraisal): surface x OMI base x the merit coefficients. The OMI base is the
    middle of the band (min and max EUR/m2) of the semester, entered by the user from the Agenzia delle Entrate
    consultation (https://www1.agenziaentrate.gov.it/servizi/Consultazione/ricerca.htm, or the map at
    https://www1.agenziaentrate.gov.it/servizi/geopoi_omi/index.php): `PUT|DELETE /api/realestate/{id}/omi/{year}/{half}`
    `{"minPerM2","maxPerM2","zone"}` (half 1 = January to June; `SEMESTER`, `OMI_RANGE`). A day uses the quote of the
    latest semester that started on or before it, so past semesters can be filled in to rebuild the past. The range of
    the estimate uses the minimum and the maximum of the band. Every quote says its `source`: `MANUAL` (typed in) or
    `OMI_AUTO` (read from the site, below); typing a quote over one read from the site makes it the user's.
  - **OMI quotes read from the site** (`OmiFetch`, `OmiSite`): money reads them itself from the Agenzia delle Entrate
    public consultation, with plain HTTP and no login, the same form a person fills in (the data: CC BY 4.0, "Agenzia
    delle Entrate - OMI"). The property says where it is and which row is its own:
    `PUT /api/realestate/{id}/omi-settings` `{"province","zone","band","type","condition","auto"}` (province `TO`, zone
    `C2`, band as the site writes it, type one of `GET /api/realestate/omi/options`, condition `NORMALE`, `OTTIMO` or
    `SCADENTE`; the municipality is `municipalityCode`; `auto` needs province, municipality, zone and type:
    `OMI_NOT_SET`, `OMI_PROVINCE`, `OMI_ZONE`, `OMI_TYPE`, `OMI_CONDITION`). `GET /api/realestate/omi/zones?province=TO&
    municipality=H501` lists the zones of the newest semester, to pick one. `POST /api/realestate/{id}/omi/fetch` reads
    now, and with `auto` on it runs by itself on the 3rd of every month at 05:40 (Europe/Rome; semesters come out
    twice a year). It reads the semesters from the one of the purchase date (only the newest without one; at most 24)
    to the newest on the site, only the ones without a quote: a quote already there is never touched, and one typed in
    by the user never overwritten. One request for the semesters of the province, then two for each semester read
    (the zones of that semester, the quotes of the zone), one after the other with a pause of a second. The outcome is
    on the property (`omiCheckedAt`, `omiStatus`: `OK`, `NOT_SET`, `OFF`, `UNREACHABLE`, `HTTP_<code>`, `BAD_PAGE` when
    the page is not the one expected, `NO_DATA`, `NO_ZONE`, `NO_ROW`); a semester that fails stops the reading and
    nothing of it is saved. Off for the whole server with `MONEY_OMI_ENABLED=false` (`app.omi.enabled`).
  - **The coefficients** (`GET /api/realestate/coefficients`, options and default factors, documented in
    `RealEstateCoefficients`): energy class (E = 1, A4 1.15 ... G 0.95), condition (OMI quotes are for normal
    condition: fair = 1, to renovate 0.80 ... new 1.15), floor and lift (ground 0.90 ... top floor with lift 1.05),
    exposure and light (0.95 to 1.06), building age and quality (0.90 to 1.10), extras that multiply (garage 1.05,
    parking 1.03, cellar 1.02, balcony 1.02, terrace 1.04, garden 1.04; the cadastral surface already counts the
    balconies and cellar of the unit). An option not set is 1. Own factors per property: `PUT /api/realestate/{id}/factors`
    `[{"coefficient","option","factor"}]` (the whole list; 0.5 to 1.5; `OPTION`, `FACTOR_RANGE`).
    `POST /api/realestate/estimate` estimates what is given (surface, band, options, own factors) and saves nothing.
  - **Changes over time**: what the property is like from a day on, `POST /api/realestate/{id}/changes`,
    `PUT|DELETE .../changes/{cid}` with `{"effectiveOn","note","surfaceM2","energyClass","condition","floorLift",
    "exposure","building","extras"}`: every field left out stays as before (`extras`: the whole list, `[]` for none).
    One change per day (`CHANGE_DATE_TAKEN`), not in the future. Each change has costs, all fields optional:
    `POST .../changes/{cid}/costs` `{"amount","paidOn","note"}` or `{"bankTransactionId"}` (a copy of that movement's
    amount, day and description; the movement is not changed; `NOT_OUTGOING`, `ALREADY_LINKED`), `DELETE
    .../costs/{costId}`. `GET .../changes/{cid}/candidates?before=365&after=90&min=1000` lists the outgoing movements
    from `before` days before the change to `after` days after it, of at least `min` or with words of works on a home in
    the description (ristrutturazione, 16-bis, bonifico parlante, ecobonus, superbonus, detrazione...), those first;
    read only, at most 100.
  - `GET /api/realestate/{id}/details` gives everything the page shows: the value today (`value`, `kind`,
    `ownedValue`), today's estimate with its breakdown (base, surface, each factor, product, value, low, high), the
    points of the value, the changes with their costs, what each added to the estimate on its day (`gain`, same quote
    before and after) and what it cost (`spent` in the property's currency, `otherCosts`), the quotes, the valuations,
    the own factors and the coefficients.
  - **Migration** (tenant V11): every `current_estimated_value` became a `MIGRATED` valuation on the purchase date
    (today when there is none), so every day of the net worth keeps the value it had. The one difference: a property
    saved without a value (only possible before the checks) now counts its purchase price.
- **Categories and fixed costs**: every movement can have a category (`GET|POST /api/categories`,
  `PUT|DELETE /api/categories/{id}` with `{"name","fixed"}`; `fixed`: a fixed cost, like rent, bills, insurance). Rules
  give it (`POST /api/categories/rules`, `PUT|DELETE /api/categories/rules/{id}` with
  `{"categoryId","pattern","direction":"IN|OUT"|null,"accountId"|null}`): a description that contains the text, without
  caring about upper case and repeated spaces, gets the category; when more rules match, the longest text wins. The
  rules work on every new movement, from a file, typed in or from the bank (also the next syncs); the movements already
  there change only with `POST /api/categories/apply` `{"dryRun":true}` (how many would get a category, change it, lose
  it) and then `{"dryRun":false}`. `PUT /api/movements/{id}/category` `{"categoryId","rule":{"pattern","direction",
  "onlyThisAccount"}}` chooses the category of one movement by hand (no rule changes it any more; `categoryId` null frees
  it), optionally with a rule made from it, and answers what "apply" would change after it. Every movement says its
  category and `categorySource` (`RULE`, `MANUAL`); `GET /api/categories` also counts the movements without one.
  Deleting a category deletes its rules, its movements stay without one. Codes: `NAME_REQUIRED`, `NAME_TOO_LONG` (60),
  `NAME_TAKEN`, `TOO_MANY` (200 categories, 1000 rules), `PATTERN_REQUIRED`, `PATTERN_TOO_SHORT` (2), `PATTERN_TOO_LONG`
  (100), `DIRECTION`, `ACCOUNT`, `CATEGORY`, `RULE_EXISTS`.
  `GET /api/fixed-costs?months=12` (1 to 36) gives, over the last complete months (this month is not complete; later
  when the data start later: `monthsUsed`, `from`, `to`), for every fixed category and in all: what went out minus the
  refunds (`total`), the average a month (`monthly`), the year (`yearly` = monthly x 12, so a cost paid once a year counts
  for a twelfth every month), this month so far (`thisMonth`); `setAside`, the monthly average rounded up to the next 10
  euro (`roundingStep`); and what comes next (`upcoming`), for every rule of a fixed category (the movements given by
  hand without one: one group) and currency: the cadence from the dates of all the payments (one per day), that is the
  median gap if at least 60% of the gaps are in the same band (`MONTHLY` 26-35 days, `BIMONTHLY` 54-68, `QUARTERLY`
  82-100, `SEMIANNUAL` 165-200, `ANNUAL` 340-390) with at least 3 payments (2 for half-yearly and yearly), otherwise
  `UNKNOWN`; `expectedOn` = last payment + cadence (`late` once passed; a whole cadence late it has stopped and is left
  out), `amount` = median of the last 6 payments. Only euro in the totals: other currencies are in `otherCurrencies`,
  never converted. The sample data come with seven categories and their rules (four fixed, with a monthly, a
  two-monthly and a yearly cost); real accounts start with none.
- **Planned expenses** (a car, a roof, a boiler: a cost that comes back every N years): `GET|POST /api/planned-expenses`,
  `PUT|DELETE /api/planned-expenses/{id}` with `{"name","amount","referenceMonth":"2021-05","everyYears","nextDue":
  "2033-05"}` (euro at the prices of the reference month, which is not in the future; N from 1 to 100). The amount is
  indexed with the real Italian inflation: amount x P(month) / P(reference month), P the HICP index for the months it
  has and, after its last month, that index growing at the default inflation (the 10-year average, 2% without data).
  `dueMonth` is `nextDue`, or N years later as many times as needed once it has passed. Every item gives `amountToday`
  (euro of today), `amountAtDue` (euro of the due month), `monthlySetAside` = amountAtDue / (N x 12) and `yearly` =
  amountToday / N; the list gives their totals, the rate used and the last month of the index. FIRE counts the yearly
  total as a separate part of the expenses (`plannedYearly`), also after financial independence; nothing is added to the
  movement-based numbers. Codes: `NAME_REQUIRED`, `NAME_TOO_LONG`, `AMOUNT_REQUIRED`, `AMOUNT_RANGE`,
  `PLANNED_REFERENCE`, `DATE_IN_FUTURE`, `PLANNED_EVERY_YEARS`, `PLANNED_NEXT_DUE`, `DATE_RANGE`, `TOO_MANY` (500).
- **Plan**: where the investments are going, in place of a spreadsheet. `GET /api/plans` lists the plans (the one saved
  last first, each with planned against real) and the inputs from money: the value of the investments today, the money
  put in (`invested`, the cost of what is held: the base of the taxes), the monthly payment (purchases with their fees
  minus sales of the last 12 months, divided by 12, or by the months since the first purchase when fewer; never below
  zero; `monthlyMonths`) and the yearly return so far (`historicalRate`: the XIRR of the investments page, in percent, for
  reference). `POST /api/plans` `{"name","config"}` creates a plan, `PUT /api/plans/{id}` saves a new version (the ones
  before stay: `GET /api/plans/{id}?version=n`), `DELETE /api/plans/{id}` deletes it with its versions; "duplicate as a
  scenario" is a `POST` with the values of another. `config`: `targetDate`, `startValue`, `invested`, `monthly`, each with
  `*Own` (true: the user's own value; false: on saving money's value of that day is taken instead), `inflation`,
  `taxRate`, `ratePrudent`, `rateBase`, `rateOptimistic` (percent a year; empty: 2, 26, 3, 5, 7) and `events`
  (`{"kind":"ONE_OFF|MONTHLY","date","amount","label"}`: money in (+) or out (-) once in the month of the date, or the
  monthly payment changing by the amount from that month on). `POST /api/plans/projection` `{"config","monteCarlo"}`
  computes without saving. The arithmetic, month by month from this month (0) to the month of the target date: the
  payment of the month goes in, then the events of the month, then the month grows, V = V x (1 + r_m) with r_m =
  (1 + r)^(1/12) - 1 (twelve months give exactly r; r / 12 would give more). Money in adds to the value and to the money
  put in; money out takes from the value (never below zero) and lowers the money put in in the same proportion. At the
  target date, for each scenario: before taxes (`gross`), the tax on the gain only, `taxRate x max(0, value - invested)`,
  after it (`afterTax`) and after it in euro of today (`real` = afterTax / (1 + inflation)^years, with the exact years
  from today to the target date: whole years plus the days left over the length of that year); and the values month by
  month (`labels` yyyy-MM, `prudent`, `base`, `optimistic`, `invested` of the base one). Monte Carlo
  (`monteCarlo: true`): 2000 paths with the same payments and events, each month growing by exp(m + s z) with z normal and
  m, s the mean and standard deviation of the real monthly log returns of the portfolio (from the history of the
  investments page, end of every complete month, the money put in during the month taken out); percentiles `p5`, `p50`,
  `p95` at every month of the plan; fixed seed (the same plan gives the same band); fewer than 6 months of history:
  `available: false`, `HISTORY_TOO_SHORT`. Planned against real: the value of the investments at the end of every month
  from the month of the first version is kept (table `plan_snapshot`), taken on the first of the next month at 04:15
  (Europe/Rome) or filled in from the history of the investments when missing (also on reading); a month kept is never
  changed. `tracking` compares it with the base scenario of the version from the day it was saved (in the month of saving
  nothing happens, then one step a month): `status` `ON_TRACK` (within 5% of the planned value), `ABOVE`, `BELOW`, with
  `gap` (actual - planned) and `gapShare`, or `WAITING` with `nextCheck` until the first month is complete. Codes:
  `NAME_REQUIRED`, `NAME_TOO_LONG` (60), `TARGET_DATE` (from next month to 100 years), `START_RANGE`, `INVESTED_RANGE`,
  `MONTHLY_RANGE` (0 or more, two decimals), `RATE_RANGE` (-20 to 30), `RATE_ORDER` (prudent <= base <= optimistic),
  `INFLATION_RANGE` (-5 to 20), `TAX_RANGE` (0 to 100), `TOO_MANY_EVENTS` (50), `EVENT_KIND`, `EVENT_DATE` (on saving: from
  next month to the target month; the projection only leaves out the others), `EVENT_AMOUNT` (not 0, two decimals),
  `EVENT_LABEL` (60), `TOO_MANY` (20 plans), `TOO_MANY_VERSIONS` (1000). The sample data come with a plan in two versions,
  saved 12 and 5 months before. Only euro, as on the investments page.
- **Accounts**: registration and login with a JWT, optional "Log in with GitHub" (an account is found again only by a
  verified GitHub email), optional "forgot password" by email (`POST /api/auth/password/forgot`, then
  `/api/auth/password/reset` with the token of the link). The account's email is set from a confirmation link
  (`POST /api/account/email`, then `/api/auth/email/confirm`), also at registration. Each user has a PostgreSQL schema of their own
  (Hibernate multi-tenancy, schema per user): data never mix.
- **Single sign-on** ("Continue with raoulrondinella.dev", OpenID Connect, Zitadel), chosen with `AUTH_MODE`:
  `legacy` (default: password and GitHub, the provider off even if configured), `both`, `oidc` (only the provider:
  login, registration and password reset answer 404, no GitHub). Changing the value back is the rollback: accounts
  do not change. Public client with PKCE (no secret), registration `zitadel` of Spring Security `oauth2Login`, redirect
  URI `https://<site>/api/login/oauth2/code/zitadel`. The account is the one linked to the provider's `sub`
  (`users.idp_subject`); at the first login, only with `email_verified`, the account with the same confirmed email is
  linked, otherwise a new account (with its schema) is created; an email still waiting for its confirmation link on
  some account is refused. Back at `/login#token=...&id_token=...` or `/login#oidc-error=<code>` (`email-unverified`,
  `email-unconfirmed`, `already-linked`, `unavailable`, `failed`). `GET /api/auth/providers` says `oidc`, `oidcUrl`
  and `oidcLogoutUrl` (the provider's `end_session_endpoint` with `client_id` and `post_logout_redirect_uri`
  `<MONEY_WEB_URL>/`; the web app adds `id_token_hint`). The provider is read from its discovery document after the
  start, never before: if it is down the site starts and the other logins work.
- **Link to raoulrondinella.dev** (settings page): an account logged in with its password or GitHub is linked to a
  person of the provider whatever the two emails are. `POST /api/account/oidc-link` answers `{"url"}` (the provider's
  button with `?link=<request>`): the request is signed with a key of its own (never a login token), valid 2 minutes
  and once, bound to the browser by a `__Host-money-oidc-link` cookie. The authorization request (state, PKCE, nonce)
  then stands for that account for 10 minutes and once; back from the provider the `sub` is saved on it, never by
  email: refused if another account has it (`already-linked`) or if the account has another one (`other-subject`).
  Back at `/settings#oidc-link=linked&id_token=...` or `/settings#oidc-link-error=<code>` (also `expired`,
  `unavailable`, `failed`). `DELETE /api/account/oidc-link` unlinks (409 `only-login` with `AUTH_MODE=oidc`).
  `GET /api/account` says `oidc`, `oidcLinked`, `oidcCanUnlink`; with the provider off both endpoints answer 404.

- **Demo sandboxes** ("Try the demo", `MONEY_DEMO_ENABLED=true`; off by default, then `POST /api/demo` answers 404):
  `POST /api/demo`, without a login, makes an account `demo-<10 random characters>` with no email and no password
  anybody knows, the `demo` flag and `expires_at` 24 hours later (`MONEY_DEMO_HOURS`), its own schema with the sample
  data, and answers `{"token"}` like a login (201). `GET /api/auth/providers` says `demo`; `GET /api/account` says
  `demo` and, for a sandbox, `expiresAt` and `demoHours`. Limits: `MONEY_DEMO_PER_IP` new sandboxes an hour per client
  address (3, `X-Real-IP` from swag) and `MONEY_DEMO_MAX_ACTIVE` open at the same time (50), then 429 with the code
  `DEMO_LIMIT_IP` or `DEMO_FULL` in `code` and `message`. A sandbox can write anything inside its schema (movements,
  categories, plans, assets...), but what goes outside is refused before the endpoint, with a code: 403
  `DEMO_NO_BANKING` (every `/api/banking`), `DEMO_NO_EMAIL` (`POST /api/account/email`), `DEMO_NO_SSO`
  (`/api/account/oidc-link`), `DEMO_NO_PRICES` (symbol preview and choice: Alpha Vantage), and 413
  `DEMO_UPLOAD_TOO_LARGE` with `limitKb` for a bank, broker or prices file over `MONEY_DEMO_MAX_UPLOAD_KB` (256).
  The market is never asked for the prices of a sandbox (the sample funds have their own, a file may bring more), so
  the free quota of Alpha Vantage is not spent by visitors. Past `expires_at` its token stops working; every hour
  (minute 7) a job removes the sandboxes past their end with their schema (email links and bank states go with the
  row): the delete itself requires `demo` and the `demo-` prefix, the database refuses a demo row without them, and
  nobody can register a `demo-` username, so no other account can ever be removed by it.

- **API access with tokens** (scripts, automations; off unless the four variables below are set): besides its own
  login tokens, the API accepts the access tokens and personal access tokens (PATs) of the site's OpenID provider
  (Zitadel), checked by token introspection with this app's API application. Accepted when the token is active, for
  the provider's project `MONEY_API_PROJECT_ID`, with the role `api.read` or `api.write`, and stands for an account
  linked to the provider ("Link to raoulrondinella.dev": the token's `sub`, or for a machine user the user metadata
  `acts_for`). The request then runs as that account, like after a login. `api.read` allows only GET and HEAD,
  plus the movements searches that take their query in a POST body (`POST /api/money-accounts/movements`,
  `POST /api/money-accounts/{id}/movements`); anything else 403 `API_READ_ONLY`. Never with a token, whatever the role (403 `API_SESSION_ONLY`): everything under
  `/api/account` except `GET /api/account` (email, single sign-on link), starting or removing a bank connection
  (`POST /api/banking/links`, `DELETE /api/banking/links/{id}`). No role: 403 `API_NO_ROLE`; no linked account: 403
  `API_NO_ACCOUNT`; a token that is expired, revoked, of a deactivated user, unknown or for another project: the usual
  401. Answers are kept 60 seconds (`app.api.cache-seconds`), by the SHA-256 of the token: revoking in the provider
  counts within a minute. Tokens are managed and revoked in the provider, not here. `GET /api/account` says
  `apiAccess`. Example with a token in a file (never on the command line):

  ```bash
  printf 'Authorization: Bearer %s
' "$TOKEN" > /tmp/auth-header   # e.g. from a secrets manager
  curl -H @/tmp/auth-header https://money.example.org/api/money-accounts/movements/latest
  ```

  In Bruno: Auth > Bearer Token with the token (later: OAuth 2.0 Authorization Code with PKCE against the provider).

API docs: `/swagger-ui.html` on the backend, when `MONEY_API_DOCS=true` (on in the local run).

## Stack

Java 21, Spring Boot 4, Spring Security, JPA/Hibernate, Flyway, PostgreSQL. Tests run on an embedded
PostgreSQL (real binaries from Maven, no Docker needed).

## Run

```bash
mvn verify                      # tests
mvn spring-boot:test-run        # backend on :8080 with an embedded, empty PostgreSQL
```

With your own PostgreSQL: `DB_URL=jdbc:postgresql://host:5432/money DB_USER=money DB_PASSWORD=... mvn spring-boot:run`.
The database user must be able to create schemas in its database (one schema per registered user).

| variable | default | |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/money` | JDBC URL |
| `DB_USER` / `DB_PASSWORD` | `money` / empty | credentials |
| `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` | empty (off) | GitHub OAuth App for "Log in with GitHub", callback `https://<site>/api/login/oauth2/code/github` |
| `AUTH_MODE` | `legacy` | `legacy`, `both` or `oidc` (see "Single sign-on"); `oidc` without the two below: no start |
| `MONEY_OIDC_ISSUER` | empty (off) | issuer of the OpenID provider, e.g. `https://auth.example.org` (discovery at `/.well-known/openid-configuration`) |
| `MONEY_OIDC_CLIENT_ID` | empty (off) | client id of a public client with PKCE at the provider |
| `MONEY_API_CLIENT_ID` / `MONEY_API_CLIENT_SECRET` | empty (off) | API application of the provider (client secret, Basic) used for the token introspection of the API access |
| `MONEY_API_PROJECT_ID` | empty (off) | id of the provider's project the API tokens must be for (roles `api.read`, `api.write`); with `MONEY_OIDC_ISSUER` |
| `MONEY_JWT_SECRET` | random at every start | HMAC key (>= 32 random characters, otherwise no start) of the login tokens |
| `MONEY_PRICES_API_KEY` | empty (Yahoo and CSV only) | Alpha Vantage key for the prices of the investments (free plan) |
| `SMTP_HOST` / `SMTP_PORT` | empty (off) / `587` | SMTP relay for the emails (STARTTLS required) |
| `SMTP_USERNAME` / `SMTP_PASSWORD` | empty (off) | SMTP credentials |
| `MAIL_FROM` | empty (off) | sender address, e.g. `noreply@example.org` (shown as "Money Manage") |
| `MONEY_WEB_URL` | empty (off) | public URL of the web app (e.g. `https://money.example.org`): the links in the emails point there |
| `MONEY_ENABLEBANKING_APP_ID` | empty (off) | Enable Banking application id (the JWT `kid`); its redirect URLs must include `<MONEY_WEB_URL>/api/banking/callback` |
| `MONEY_ENABLEBANKING_KEY` | empty (off) | the application's private key: its PEM file in base64 on one line (`base64 -w0 key.pem`) |
| `MONEY_BANKING_USERS` | empty (off) | ids of the users who may use open banking, comma separated (the others get 404) |
| `MONEY_CORS_ORIGINS` | empty (closed) | only for a web app on another origin |
| `MONEY_OMI_ENABLED` | `true` | `false`: money never reads the OMI quotes from the Agenzia delle Entrate site |
| `MONEY_DEMO_ENABLED` | `false` | `true`: "Try the demo", `POST /api/demo` makes a sandbox with the sample data |
| `MONEY_DEMO_PER_IP` | `3` | new sandboxes an hour from one client address |
| `MONEY_DEMO_MAX_ACTIVE` | `50` | sandboxes open at the same time, for the whole site |
| `MONEY_DEMO_HOURS` | `24` | how long a sandbox lasts |
| `MONEY_DEMO_MAX_UPLOAD_KB` | `256` | largest file a sandbox uploads |
| `MONEY_API_DOCS` | `false` | `true`: OpenAPI description and Swagger UI on `/v3/api-docs` and `/swagger-ui.html` |

## Security

- Every user has a schema `u<id>` of their own, chosen by the server from the logged-in account (never from the
  request); the tests check that two users never see each other's data, endpoint by endpoint.
- Passwords with BCrypt; login tokens signed HMAC-SHA256, valid 24 hours. "Log in with GitHub" links only a
  verified email.
- Login with the username (any case: usernames differing only in case cannot be registered) or with the account's
  confirmed email (also the GitHub one), same answer for every failure. A password reset also gives an account born
  from "Log in with GitHub" a password; the mail and the reset page say the username to log in with.
- Login: after 5 wrong passwords an account is refused for 15 minutes (username and email share the count; also for
  usernames that do not exist);
  at most 30 registrations every 15 minutes for the whole site. The reverse proxy also limits per address.
- Errors: unexpected ones answer "Unexpected error" and are logged with the exception class and the endpoint,
  never with their message (it can hold amounts or descriptions); SQL errors are not logged. The errors of the
  handler (`NOT_FOUND`, `DATA_CONFLICT`, `BAD_PARAMETER`, `BAD_BODY`, `FILE_TOO_LARGE`, `UNEXPECTED`), of the reset
  link (`LINK_INVALID`), of the imports (`FILE_UNREADABLE` with `bank`, `CSV_EMPTY`, `CSV_UNREADABLE`,
  `AMOUNT_REQUIRED`, `PENSION_FUND_CHOICE`) and of the investments page (`CSV_TOO_MANY_LINES` with `max`, `CSV_LINE_INVALID` with `line`,
  `CSV_NO_PRICES`, `ISIN_NOT_FOUND`, `SYMBOL_INVALID`, `SYMBOL_NO_PRICES`, `PRICES_LIMIT`, `PRICES_OFF`) carry a
  `code` next to the English `message`: the web app shows its own words for the code, the message only for a code
  it does not know.
- Password reset by email: on only when all the SMTP variables, `MAIL_FROM` and `MONEY_WEB_URL` are set (otherwise
  the endpoints answer 404 and the web app hides it). The request always answers 202, whether an account has the
  email or not, and the mail leaves in the background (same timing). The link holds 32 random bytes, the database
  keeps only their SHA-256; it works once, for 30 minutes, and a new password voids the other links. At most 10
  requests per hour per client address (then 429), 3 mails per hour per email and 50 per hour for the site (then
  nothing is sent, same answer). An email becomes the account's only once confirmed from a link (24 hours), so
  nobody can attach an address they do not own. Tokens travel in the body and, in the links, in the
  URL fragment: never in an access log. Emails and tokens are never logged.
- Demo sandboxes: see above. Created one at a time (the cap cannot be passed by two requests together), never with
  an email or a usable password; the limit per address is in memory (a restart forgets it), the cap is counted in
  the database. Nothing they do leaves the server: no bank, no mail, no single sign-on, no market.
- API tokens of the provider: introspected (never decoded locally), cached 60 seconds by their SHA-256; never
  logged, neither the token nor its hash. Read-only tokens only read; account, sign-on and bank-consent endpoints stay
  for a logged-in person.
- Uploads up to 10 MB; amounts never travel in a URL (they would end up in the access logs).
- Open banking: off unless all three variables and `MONEY_WEB_URL` are set, and only for the listed users (404 for
  the others). The callback has no login: it is tied to a `state` of 32 random bytes, kept only as a SHA-256, valid
  once and for 10 minutes; it redirects without any code in the URL. The bank session id and the account ids stay in
  the user's schema and are never returned; only the masked IBAN is kept. The logs hold counts, link ids, Enable
  Banking's error codes and endpoints, never a body, an id, the code, the state, an IBAN, an amount or a description.

## Image

The CI publishes `ghcr.io/rr2000/money-manage-backend:main` (and `:sha-<commit>`) at every push on `main`.
The web app image (nginx) serves the app and forwards `/api` to the service `api` on port 8080.

## License

GPL-3.0, see [LICENSE](LICENSE).
