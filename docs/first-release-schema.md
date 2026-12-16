# Backend domain schema — first release

The Flyway migration `V1__create_hostel_management_schema.sql` establishes the initial PostgreSQL data model for owner accounts, multiple hostels, rooms and individual beds, hostel-scoped residents, effective-dated rent terms, bed allocation history, rent records, payment allocation, and separate security-deposit transactions.

## Tenant isolation

Each hostel is owned by one owner. A request must authenticate the owner, resolve the selected hostel, and verify ownership before loading or changing any hostel data. The frontend `X-Hostel-Id` header is a selector, not authorization. Composite foreign keys keep resident, bed, rent, and payment relationships within the same hostel.

## Rent lifecycle

Check-in creates the initial prorated and cycle rent records from the resident's effective rent terms. The daily backend generation process creates subsequent cycle records idempotently before they are due. The dues query is read-only and returns rent records whose amount exceeds their allocations. A payment is stored separately and allocated to rent records; any unallocated amount is resident rent credit. Deposit transactions never enter the rent balance.

The database stores rent terms as effective-dated rows. Billing-method changes take effect at a cycle boundary; historical rent records retain their referenced terms and calculation details. `period_end` is exclusive, preventing adjacent periods from overlapping.

## Implementation notes

- Owner login credentials are provisioned by an operator; public owner self-registration is not part of the MVP.
- Hostel defaults for monthly rent and daily rate prefill check-in. Resident-specific effective terms store the confirmed values.
- `cycle_day` is 1 for first-of-month, the join day for joining-date, or the owner-selected day for custom billing. The billing service clamps a missing cycle date to that month's last day.
- Outstanding rent and deposit balances are derived from immutable rent/payment allocation or deposit transaction history. Do not silently overwrite financial transactions.
- The migration defines persistence only; controllers, authentication, billing services, and scheduled generation still need implementation.
