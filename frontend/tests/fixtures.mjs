import { randomUUID } from 'node:crypto';
import { expect } from '@playwright/test';

export const demoMovie = 'Pushpa 2: The Rule';

export async function json(response, status = 200) {
  expect(response.status(), response.url()).toBe(status);
  return response.json();
}

export function newAccount() {
  return {
    name: 'Rumaal Test Guest',
    email: `feature-${randomUUID()}@example.test`,
    password: 'Feature-demo-2026',
  };
}

export async function registerAndSignIn(request) {
  const account = newAccount();
  await json(await request.post('/api/users/register', { data: account }), 201);
  return json(await request.post('/api/users/login', { data: account }));
}

export async function demoShows(request) {
  const { content } = await json(await request.get('/api/movies/search', { params: { title: demoMovie } }));
  const movie = content.find(entry => entry.title === demoMovie);
  expect(movie).toBeDefined();
  return json(await request.get(`/api/shows/movie/${movie.id}`));
}

export function authorization(account) {
  return { headers: { Authorization: `Bearer ${account.accessToken}` } };
}

export function availableSeats(request, showId, account) {
  const options = account ? authorization(account) : undefined;
  return request.get(`/api/bookings/show/${showId}/available-seats`, options).then(response => json(response));
}

export function holdSeats(request, account, showId, seatIds) {
  return request.put(`/api/bookings/show/${showId}/holds`, {
    ...authorization(account),
    data: { seatIds },
  });
}

export function book(request, account, showId, seatIds, key = randomUUID()) {
  return request.post('/api/bookings', {
    headers: { ...authorization(account).headers, 'Idempotency-Key': key },
    data: { userId: account.userId, showId, seatIds },
  });
}

export function cancel(request, account, bookingId) {
  return request.put(`/api/bookings/${bookingId}/cancel`, authorization(account));
}
