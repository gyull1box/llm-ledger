import http from 'k6/http';
import { randomBytes } from 'k6/crypto';

const gateway = (__ENV.GATEWAY_URL || 'http://127.0.0.1:8080').replace(/\/$/, '');

export function uuid() {
    const bytes = new Uint8Array(randomBytes(16));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

export function requireUser(variable) {
    const userId = __ENV[variable];
    if (!userId || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(userId)) {
        throw new Error(variable + ' must contain a seeded user UUID');
    }
    return userId;
}

export function balance(userId) {
    const response = http.get(gateway + '/v1/credits/' + userId, { tags: { phase: 'admin' } });
    if (response.status !== 200) {
        throw new Error('Account lookup returned ' + response.status + ' for ' + userId);
    }
    const credits = response.json('balanceCredits');
    if (!Number.isSafeInteger(credits)) {
        throw new Error('Account lookup returned an invalid credit balance');
    }
    return credits;
}

export function complete(userId, payload, params = {}) {
    return http.post(gateway + '/v1/chat/completions', JSON.stringify({
        model: 'gateway',
        stream: false,
        ...payload,
    }), {
        ...params,
        headers: {
            'Content-Type': 'application/json',
            'X-User-Id': userId,
            'Idempotency-Key': uuid(),
        },
    });
}
