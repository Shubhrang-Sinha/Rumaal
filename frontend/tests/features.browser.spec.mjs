import { expect, test } from '@playwright/test';
import { availableSeats, book, cancel, demoMovie, demoShows, holdSeats, json, newAccount, registerAndSignIn } from './fixtures.mjs';

test.beforeEach(async ({ page, baseURL }) => {
  // Keep the acceptance tests independent of external poster, font, and QR services.
  await page.route('**/*', route => new URL(route.request().url()).origin === baseURL ? route.continue() : route.abort());
});

async function signUp(page) {
  const account = newAccount();
  await page.goto('/signup');
  await page.getByPlaceholder('John Doe').fill(account.name);
  await page.getByPlaceholder('name@example.com').fill(account.email);
  await page.locator('input[type="password"]').fill(account.password);
  await page.getByRole('button', { name: 'Create Account' }).click();
  await expect(page).toHaveURL('/');
}

test('browse, book a VIP ticket, cancel it, and see the seat reopen', async ({ page }) => {
  const seatMessages = [];
  page.on('websocket', socket => {
    if (new URL(socket.url()).pathname === '/api/ws/seats') {
      socket.on('framereceived', frame => seatMessages.push(JSON.parse(frame.payload.toString()).type));
    }
  });
  await signUp(page);
  await page.getByPlaceholder(/^Search movies by title/).fill(demoMovie);
  await page.getByRole('link', { name: /Pushpa 2: The Rule/ }).click();
  await expect(page.getByRole('heading', { level: 1, name: demoMovie, exact: true })).toBeVisible();
  await page.locator('a[href^="/book/"]').first().click();
  await expect(page).toHaveURL(/\/book\/\d+$/);
  const seatMap = page.url();
  const vip = page.getByTitle(/^C1 \(VIP\)/);
  const price = (await vip.getAttribute('title')).split(' - ')[1];
  await expect.poll(() => seatMessages).toContain('AUTHENTICATED');
  await vip.click();
  await expect.poll(() => seatMessages).toContain('HOLDS_UPDATED');
  await page.getByRole('button', { name: 'Proceed to Pay' }).click();
  await page.getByRole('button', { name: `Pay ${price} & Confirm` }).click();
  await expect(page.getByRole('heading', { name: 'Booking Confirmed!' })).toBeVisible();
  await expect(page.getByText(price, { exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'View in My Bookings' }).click();
  await expect(page.getByText('CONFIRMED', { exact: true })).toBeVisible();
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByText('CANCELLED', { exact: true })).toBeVisible();
  await page.goto(seatMap);
  await expect(vip).toBeEnabled();
});

test('a stale seat selection recovers in place after another customer books it', async ({ page, request }) => {
  await signUp(page);
  const [show] = await demoShows(request);
  const rival = await registerAndSignIn(request);
  const [first, second] = (await availableSeats(request, show.id)).filter(seat => seat.seatType === 'REGULAR');
  await page.goto(`/book/${show.id}`);
  const selected = page.getByTitle(new RegExp(`^${first.seatNumber} `));
  const alternative = page.getByTitle(new RegExp(`^${second.seatNumber} `));
  await json(await holdSeats(request, rival, show.id, [first.id]), 200);
  await expect(selected).toBeDisabled();
  const rivalBooking = await json(await book(request, rival, show.id, [first.id]), 201);
  try {
    await expect(selected).toBeDisabled();
    await expect(alternative).toBeEnabled();
    await alternative.click();
    await expect(page.getByRole('button', { name: 'Proceed to Pay' })).toBeEnabled();
  } finally {
    await json(await cancel(request, rival, rivalBooking.id));
  }
  await expect(selected).toBeEnabled();
});
