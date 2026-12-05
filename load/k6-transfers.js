import http from 'k6/http';
import { check, sleep } from 'k6';

const base = __ENV.BASE_URL || 'http://localhost:8080';
const auth = 'Basic ' + btoa(`${__ENV.USERNAME || 'demo'}:${__ENV.PASSWORD || 'local-demo-change-me'}`);
const headers = { Authorization: auth, 'Content-Type': 'application/json' };

export function setup() {
  const left = http.post(`${base}/api/v1/accounts`, JSON.stringify({ currency: 'INR' }), { headers });
  const right = http.post(`${base}/api/v1/accounts`, JSON.stringify({ currency: 'INR' }), { headers });
  check(left, { 'source account created': r => r.status === 200 || r.status === 201 });
  check(right, { 'destination account created': r => r.status === 200 || r.status === 201 });
  const a = left.json('id'), b = right.json('id');
  const credit = http.post(`${base}/api/v1/accounts/${a}/entries`, JSON.stringify({ direction: 'CREDIT', amount: 1000000 }),
    { headers: { ...headers, 'Idempotency-Key': `seed-${__VU}-${Date.now()}` } });
  check(credit, { 'source seeded': r => r.status === 200 || r.status === 201 });
  return { a, b };
}

export default function (accounts) {
  const key = `vu-${__VU}-iter-${__ITER}-${Date.now()}`;
  const response = http.post(`${base}/api/v1/transfers`, JSON.stringify({ sourceAccountId: accounts.a, destinationAccountId: accounts.b, amount: 0.01 }),
    { headers: { ...headers, 'Idempotency-Key': key }, tags: { operation: 'transfer' } });
  check(response, { 'transfer completed': r => r.status === 200 });
  sleep(0.05);
}
