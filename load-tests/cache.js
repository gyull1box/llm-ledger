import { check, sleep } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { balance, complete, requireUser, uuid } from './client.js';

const vus = Number(__ENV.CACHE_VUS_PER_VARIANT || '100');
const duration = __ENV.CACHE_DURATION || '55s';
const wiremock = (__ENV.WIREMOCK_URL || 'http://127.0.0.1:8089').replace(/\/$/, '');
const measuredRequests = new Counter('cache_benchmark_requests');
const upstreamRequests = new Counter('upstream_requests');

if (!Number.isInteger(vus) || vus < 1) {
    throw new Error('CACHE_VUS_PER_VARIANT must be a positive integer');
}

export const options = {
    scenarios: {
        no_cache: { executor: 'constant-vus', vus, duration },
        warm_cache: { executor: 'constant-vus', vus, duration },
    },
    thresholds: {
        'cache_benchmark_requests{variant:no_cache}': ['count>0'],
        'cache_benchmark_requests{variant:warm_cache}': ['count>0'],
        'http_req_failed{phase:measured}': ['rate==0'],
        'http_req_duration{phase:measured,variant:no_cache}': ['p(95)>=0'],
        'http_req_duration{phase:measured,variant:warm_cache}': ['p(95)>=0'],
        'upstream_requests{variant:warm_cache}': ['count==0'],
        'upstream_requests{variant:no_cache}': ['count>0'],
        checks: ['rate==1'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)'],
    summaryTimeUnit: 'ms',
};

function body(prompt, cache) {
    return { messages: [{ role: 'user', content: prompt }], max_tokens: 32, cache };
}

function count(prompt) {
    const response = http.post(wiremock + '/__admin/requests/count', JSON.stringify({
        method: 'POST',
        urlPath: '/v1/chat/completions',
        bodyPatterns: [{ contains: prompt }],
    }), { headers: { 'Content-Type': 'application/json' }, tags: { phase: 'admin' } });
    if (response.status !== 200) {
        throw new Error('WireMock request journal query returned ' + response.status);
    }
    const value = response.json('count');
    if (!Number.isSafeInteger(value) || value < 0) {
        throw new Error('WireMock returned an invalid request count');
    }
    return value;
}

export function setup() {
    const coldUser = requireUser('NO_CACHE_USER_ID');
    const warmUser = requireUser('WARM_CACHE_USER_ID');
    if (warmUser === coldUser || balance(coldUser) <= 0 || balance(warmUser) <= 0) {
        throw new Error('Seed two distinct benchmark accounts with sufficient credits');
    }

    const run = uuid();
    const coldPrompt = 'Cache benchmark control ' + run;
    const warmPrompt = 'Cache benchmark warm ' + run;
    const warmBefore = count(warmPrompt);
    const response = complete(warmUser, body(warmPrompt, true), { tags: { phase: 'warmup' } });
    const warmBaseline = count(warmPrompt);
    if (response.status !== 200 || warmBaseline - warmBefore !== 1) {
        throw new Error('Warmup must succeed and call WireMock exactly once. Use fresh benchmark accounts.');
    }
    return { coldUser, warmUser, coldPrompt, warmPrompt, warmBaseline, coldBaseline: count(coldPrompt) };
}

export default function (data) {
    const variant = exec.scenario.name;
    const cached = variant === 'warm_cache';
    const response = complete(cached ? data.warmUser : data.coldUser,
        body(cached ? data.warmPrompt : data.coldPrompt, cached),
        { tags: { phase: 'measured', variant } });

    measuredRequests.add(1, { variant });
    check(response, { 'benchmark returns a completion': (result) => result.status === 200 }, { variant });
    sleep(0.2);
}

export function teardown(data) {
    const cold = count(data.coldPrompt) - data.coldBaseline;
    const warm = count(data.warmPrompt) - data.warmBaseline;
    upstreamRequests.add(cold, { variant: 'no_cache' });
    upstreamRequests.add(warm, { variant: 'warm_cache' });
    check({ cold, warm }, {
        'warm benchmark performs no upstream requests': (result) => result.warm === 0,
        'control benchmark reaches WireMock': (result) => result.cold > 0,
    });
}

export function handleSummary(data) {
    const lines = ['Cache benchmark (warmup and admin requests excluded)'];
    const failedRate = data.metrics['http_req_failed{phase:measured}']?.values?.rate;
    const validRun = failedRate === 0;
    if (!validRun) {
        lines.push('Measured HTTP requests failed; cache hit ratio is unavailable.');
    }
    for (const variant of ['no_cache', 'warm_cache']) {
        const latency = data.metrics['http_req_duration{phase:measured,variant:' + variant + '}'];
        const upstream = data.metrics['upstream_requests{variant:' + variant + '}'];
        const requests = data.metrics['cache_benchmark_requests{variant:' + variant + '}'];
        const requestCount = requests?.values?.count ?? 0;
        const upstreamCount = upstream?.values?.count ?? 0;
        const hitRate = requestCount === 0 || !validRun ? 'n/a' : (100 * (1 - upstreamCount / requestCount)).toFixed(1) + '%';
        const p95 = latency?.values?.['p(95)'];
        lines.push(variant + ': ' + requestCount + ' requests, ' + upstreamCount + ' upstream calls, p95 '
            + (p95 === undefined ? 'n/a' : p95.toFixed(2) + ' ms')
            + (variant === 'warm_cache' ? ', observed hit ratio ' + hitRate : ''));
    }
    return { stdout: lines.join('\n') + '\n' };
}
