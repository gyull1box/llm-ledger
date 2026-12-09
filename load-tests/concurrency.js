import { check } from 'k6';
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { balance, complete, requireUser } from './client.js';

const vus = Number(__ENV.RACE_VUS || '20');
const initialBalance = 2403;
const accepted = new Counter('accepted_requests');
const refused = new Counter('payment_required_requests');
const expectedStatus = http.expectedStatuses(200, 402);

if (!Number.isInteger(vus) || vus < 2) {
    throw new Error('RACE_VUS must be an integer greater than one');
}

export const options = {
    scenarios: {
        hold_race: { executor: 'per-vu-iterations', vus, iterations: 1, maxDuration: '30s' },
    },
    thresholds: {
        accepted_requests: ['count==1'],
        payment_required_requests: ['count==' + (vus - 1)],
        'http_req_failed{phase:race}': ['rate==0'],
        checks: ['rate==1'],
    },
};

export function setup() {
    const userId = requireUser('RACE_USER_ID');
    const credits = balance(userId);
    if (credits !== initialBalance) {
        throw new Error('Seed a fresh race account with ' + initialBalance + ' credits, found ' + credits);
    }
    return { userId };
}

export default function ({ userId }) {
    const response = complete(userId, {
        messages: [{ role: 'user', content: 'hello' }],
        max_tokens: 800,
        cache: false,
    }, { tags: { phase: 'race' }, responseCallback: expectedStatus });

    accepted.add(response.status === 200 ? 1 : 0);
    refused.add(response.status === 402 ? 1 : 0);
    check(response, {
        'race yields a completion or 402': (result) => result.status === 200 || result.status === 402,
        'admitted request has output': (result) => result.status !== 200
            || typeof result.json('choices.0.message.content') === 'string'
                && result.json('choices.0.message.content').length > 0,
    });
}

export function teardown({ userId }) {
    const credits = balance(userId);
    check(credits, {
        'balance remains nonnegative': (value) => value >= 0,
        'the admitted request was charged': (value) => value < initialBalance,
    });
}
