# Abuse reports

**Off until a report key is put in the build.** Until then a report stays on the reporter's phone.

## How it works

1. The person reporting sees exactly what will be sent, ticks a box and presses Send. It holds
   the reason, what they wrote, their `#name`, an email address if they gave one, and the text of
   their copy of the conversation. Photos and files are not included.
2. Their phone seals it with the public report key: a fresh P-256 key for each report, HKDF-SHA256,
   AES-256-GCM. The phone cannot open it again.
3. The relay keeps the sealed bytes for 60 days, with no name on them. It takes five a day from
   each person.
4. Only whoever holds the private key can open it, with `report_tool.py`, on their own computer.

If there is no connection the report goes the next time the app opens with one. Reports saved by
older versions are never sent. A report never goes to a town box.

What a report says is the reporter's word. A changed app could alter the conversation in it.

## Turning it on

1. On your own computer: `python3 report_tool.py keygen`. Back up `report-key.pem` and its password. If they are lost, waiting reports cannot be opened.
2. Put the line it prints in `app/src/main/res/values/strings.xml`, in place of the blank one.
3. Update `PRIVACY.md`, `TERMS.md`, the website and the Data safety form in the Play Console, which now have to say that reports are sent.

Never put `report-key.pem` on a server, in this repository or in the app.

## Reading them

On a relay node, as the service's own user and with its settings: `python3 server.py reports > reports.txt`.
Copy that to your computer, then `python3 report_tool.py open reports.txt`.
