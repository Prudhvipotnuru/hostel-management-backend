# Backend domain schema — first release

The Flyway migration `V1__create_hostel_management_schema.sql` establishes the initial PostgreSQL data model for owner accounts, multiple hostels, rooms and individual beds, hostel-scoped residents, effective-dated rent terms, bed allocation history, rent records, payment history, a legacy payment-allocation table, and separate security-deposit transactions.

## Tenant isolation

Each hostel is owned by one owner. A request must authenticate the owner, resolve the selected hostel, and verify ownership before loading or changing any hostel data. The frontend `X-Hostel-Id` header is a selector, not authorization. Composite foreign keys keep resident, bed, rent, and payment relationships within the same hostel.

## Rent lifecycle

Check-in creates the initial prorated and cycle rent records from the resident's effective rent terms. The daily backend generation process creates subsequent cycle records idempotently before they are due. The resident account balance is `sum(rent_records.amount) - sum(rent_payments.amount)`: a positive balance is due, while a negative balance is rent credit that automatically offsets future rent. Payments are stored without requiring rent-record allocations. For dated dues, the backend derives a FIFO oldest-first payment application for display only; it does not persist those derived applications. The dues and balance queries are read-only. Deposit transactions never enter the rent balance.

The database stores rent terms as effective-dated rows. Billing-method changes take effect at a cycle boundary; historical rent records retain their referenced terms and calculation details. `period_end` is exclusive, preventing adjacent periods from overlapping.

## Implementation notes

- Owner login credentials are provisioned by an operator; public owner self-registration is not part of the MVP.
- Hostel defaults for monthly rent and daily rate prefill check-in. Resident-specific effective terms store the confirmed values.
- `cycle_day` is 1 for first-of-month, the join day for joining-date, or the owner-selected day for custom billing. The billing service clamps a missing cycle date to that month's last day.
- Rent balances are derived from immutable rent records and payment history; deposit balances are derived from deposit transactions. Older `rent_payment_allocations` rows remain for historical compatibility but are no longer used to calculate dues or credits.
- The API, authentication, rent services, and scheduled generation are implemented in the backend. The frontend uses these API routes for the first-release workflows.
## Local setup and owner provisioning

Flyway applies V1 and V2 when the backend starts. Configure `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` as before, then set stable random secrets before starting Spring Boot. Keep these values private and reuse the same JWT secret when restarting the backend so existing access tokens remain valid until expiry.

In PowerShell, generate values (save them in your private environment configuration for future runs; do not commit them):

```powershell
$bytes = New-Object byte[] 48
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$env:HMS_JWT_SECRET = [Convert]::ToBase64String($bytes)
$rng.GetBytes($bytes)
$env:HMS_PROVISIONING_KEY = [Convert]::ToBase64String($bytes)
$env:HMS_REFRESH_COOKIE_SECURE = 'false' # local HTTP only
```

Start the backend in that same PowerShell session. Provision an owner once using the admin-only endpoint; replace the sample values and keep the password secure:

```powershell
$headers = @{ 'X-Provisioning-Key' = $env:HMS_PROVISIONING_KEY }
$body = @{
  fullName = 'Hostel Owner'
  email = 'owner@example.com'
  phoneNumber = '9876543210'
  password = 'Use-a-private-password-of-12-chars-minimum'
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/v1/admin/owners' -Headers $headers -ContentType 'application/json' -Body $body
```

Then sign in through the frontend with either the provisioned email or phone and the password. For production, use HTTPS and set `HMS_REFRESH_COOKIE_SECURE=true`. V2 makes resident phone numbers globally unique; if the database already contains duplicate resident phone numbers, resolve those before migration can finish.
