import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  authorization, availableSeats, book, cancel, demoMovie, demoShows, holdSeats, json, newAccount, registerAndSignIn,
} from './fixtures.mjs';

test('catalog filters lead to seven days of bookable shows', async ({ request }) => {
  const catalog = await json(await request.get('/api/movies?size=50'));
  expect(catalog.content.map(movie => movie.title)).toContain(demoMovie);
  for (const [filter, value] of [['genre', 'Action'], ['language', 'Telugu']]) {
    const { content } = await json(await request.get(`/api/movies/${filter}/${value}?size=50`));
    expect(content.map(movie => movie.title)).toContain(demoMovie);
  }
  const shows = await demoShows(request);
  expect(new Set(shows.map(show => show.showDate)).size).toBe(7);
  const { id, screen } = shows[0];
  expect(screen.theater.city.name).toBeTruthy();
  const layout = await json(await request.get(`/api/seats/screen/${screen.id}`));
  expect(layout).toHaveLength(25);
  expect(new Set(layout.map(seat => seat.seatType))).toEqual(new Set(['REGULAR', 'PREMIUM', 'VIP']));
  expect((await availableSeats(request, id)).every(seat => layout.some(place => place.id === seat.id))).toBe(true);
});

test('account validation, duplicate signup, and sign in', async ({ request }) => {
  const account = newAccount();
  await json(await request.post('/api/users/register', { data: { ...account, password: 'short' } }), 400);
  const registered = await json(await request.post('/api/users/register', { data: account }), 201);
  expect(registered).not.toHaveProperty('password');
  await json(await request.post('/api/users/register', { data: account }), 409);
  await json(await request.post('/api/users/login', { data: { ...account, password: 'incorrect' } }), 404);
  const session = await json(await request.post('/api/users/login', { data: account }));
  expect(session.userId).toBe(registered.id);
  expect(session.accessToken).toBeTruthy();
});

test('confirmed tickets have the tier total, support retries, and release seats on cancellation', async ({ request }) => {
  const customer = await registerAndSignIn(request);
  const other = await registerAndSignIn(request);
  const [show] = await demoShows(request);
  const available = await availableSeats(request, show.id);
  const seatIds = ['REGULAR', 'PREMIUM', 'VIP'].map(tier => available.find(seat => seat.seatType === tier).id);
  const key = randomUUID();
  await json(await book(request, customer, show.id, seatIds, key), 409);
  await json(await holdSeats(request, customer, show.id, seatIds), 200);
  await json(await holdSeats(request, other, show.id, [seatIds[0]]), 409);
  for (const seat of await availableSeats(request, show.id, other)) expect(seatIds).not.toContain(seat.id);
  expect((await availableSeats(request, show.id, customer)).map(seat => seat.id)).toEqual(expect.arrayContaining(seatIds));
  const created = await json(await book(request, customer, show.id, seatIds, key), 201);
  try {
    expect(created.status).toBe('CONFIRMED');
    expect(created.totalPrice).toBe(show.ticketPrice * 3 + 150);
    expect(new Set(created.seats.map(seat => seat.id))).toEqual(new Set(seatIds));
    const retried = await json(await book(request, customer, show.id, seatIds, key), 201);
    expect(retried.id).toBe(created.id);
    const ticket = `/api/bookings/${created.id}`;
    expect((await request.get(ticket)).status()).toBe(403);
    await json(await request.get(ticket, authorization(other)), 403);
    expect((await json(await request.get(ticket, authorization(customer)))).status).toBe('CONFIRMED');
    const history = await json(await request.get(`/api/bookings/user/${customer.userId}`, authorization(customer)));
    expect(history.content.map(booking => booking.id)).toEqual([created.id]);
    for (const seat of await availableSeats(request, show.id)) expect(seatIds).not.toContain(seat.id);
    await json(await holdSeats(request, other, show.id, [seatIds[0]]), 409);
  } finally {
    expect((await json(await cancel(request, customer, created.id))).status).toBe('CANCELLED');
  }
  expect((await availableSeats(request, show.id)).map(seat => seat.id)).toEqual(expect.arrayContaining(seatIds));

  await json(await holdSeats(request, other, show.id, seatIds), 200);
  const rebooked = await json(await book(request, other, show.id, seatIds), 201);
  await json(await cancel(request, other, rebooked.id));
});

test('two customers requesting the same seat concurrently produce one booking', async ({ request }) => {
  const customers = await Promise.all([registerAndSignIn(request), registerAndSignIn(request)]);
  const [show] = await demoShows(request);
  const [seat] = await availableSeats(request, show.id);
  const responses = await Promise.all(customers.map(async customer => {
    const hold = await holdSeats(request, customer, show.id, [seat.id]);
    return hold.ok() ? book(request, customer, show.id, [seat.id]) : hold;
  }));
  try {
    expect(responses.map(response => response.status()).sort()).toEqual([201, 409]);
    expect((await availableSeats(request, show.id)).map(available => available.id)).not.toContain(seat.id);
  } finally {
    for (const [index, response] of responses.entries()) {
      if (response.status() === 201) {
        const booking = await response.json();
        await json(await cancel(request, customers[index], booking.id));
      }
    }
  }
});
