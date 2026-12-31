import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

const button = (page, name) => page.getByRole('button', { name, exact: true });
const link = (page, name) => page.getByRole('link', { name, exact: true });
const unique = () => 'e2e' + randomUUID().replaceAll('-', '');

async function register(page, representative = false) {
  const username = unique();
  const password = 'Aa1!' + randomUUID();
  await page.goto('/register');
  await page.getByRole('radio', { name: representative ? /Organization Representative/ : /Individual Citizen/ }).check();
  await page.getByLabel('Full name').fill('Test Citizen');
  await page.getByLabel('Email address').fill(username + '@example.com');
  await page.getByLabel('Username').fill(username);
  await page.getByLabel('Password').fill(password);
  const registration = page.waitForRequest(r => r.method() === 'POST' && r.url().endsWith('/identity/register'));
  await button(page, 'Sign up').click();
  const category = (await registration).postDataJSON().accountCategory;
  await expect(page).toHaveURL(/\/login$/);
  await page.getByLabel('Username or email address').fill(username);
  await page.getByLabel('Password').fill(password);
  await button(page, 'Sign in').click();
  await expect(button(page, 'Sign out')).toBeVisible();
  return category;
}

test('REBOOT-89 exige una elección explícita', async ({ page }) => {
  await page.goto('/register');
  await expect(page.getByRole('radio', { name: /Individual Citizen/ })).not.toBeChecked();
  await expect(page.getByRole('radio', { name: /Organization Representative/ })).not.toBeChecked();
});

for (const category of ['INDIVIDUAL', 'ORGANIZATIONAL']) {
  test(`REBOOT-89 registro y navegación ${category}`, async ({ page }) => {
    const organizational = category === 'ORGANIZATIONAL';
    expect.soft(await register(page, organizational)).toBe(category);
    const nav = page.getByRole('navigation', { name: 'Main navigation' });
    if (organizational) {
      await expect(link(nav, 'Register organization')).toBeVisible();
      await expect.soft(link(nav, 'My devices')).toHaveCount(0);
      await expect.soft(link(nav, 'My publications')).toHaveCount(0);
      await page.goto('/devices');
      await expect(link(nav, 'Register organization')).toBeVisible();
      await expect(button(page, 'Register device')).toHaveCount(0);
    } else {
      await expect(link(nav, 'My devices')).toBeVisible();
      await expect(link(nav, 'My publications')).toBeVisible();
      await expect(link(nav, 'Register organization')).toHaveCount(0);
    }
  });
}

test('registro, sesión, cierre y rutas protegidas', async ({ page }) => {
  await register(page);
  const logout = page.waitForResponse(r => r.url().endsWith('/logout') && r.request().method() === 'POST');
  await button(page, 'Sign out').click();
  expect((await logout).ok()).toBeTruthy();
  await expect(button(page, 'Sign out')).toHaveCount(0);
  for (const path of ['/devices', '/organizations/mine', '/publications/new']) {
    await page.goto(path);
    await expect(page).toHaveURL(/\/login$/);
  }
});

test('validación de registro y credenciales inválidas', async ({ page }) => {
  await page.goto('/register');
  await page.getByLabel('Email address').fill('invalid');
  await page.getByLabel('Password').fill('short');
  await button(page, 'Sign up').click();
  for (const field of ['Email address', 'Password']) {
    expect(await page.getByLabel(field).evaluate(input => input.validity.valid)).toBe(false);
  }
  await link(page, 'Sign in').click();
  await page.getByLabel('Username or email address').fill(unique());
  await page.getByLabel('Password').fill(randomUUID());
  const login = page.waitForResponse(r => r.url().endsWith('/login') && r.request().method() === 'POST');
  await button(page, 'Sign in').click();
  expect((await login).status()).toBe(401);
  await expect(page.getByRole('alert')).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);
});

test('representante registra y consulta su organización', async ({ page }) => {
  await register(page, true);
  const name = unique();
  await page.goto('/organizations/new');
  await page.getByLabel('Name', { exact: true }).fill(name);
  await page.getByLabel('Type', { exact: true }).selectOption({ index: 1 });
  await button(page, 'Register organization').click();
  await expect(page.getByText(name, { exact: true }).first()).toBeVisible();
  await page.goto('/organizations/mine');
  await expect(page.getByText(name, { exact: true }).first()).toBeVisible();
});

async function device(page) {
  await register(page);
  await page.goto('/devices');
  await button(page, 'Register device').click();
  await page.getByLabel('Device type').fill('Laptop');
  await page.getByLabel('Model').fill(unique());
  await page.getByLabel('Condition').selectOption('WORKING');
  await button(page, 'Register device').click();
  await expect(page.getByText('Device registered.')).toBeVisible();
}

async function archive(page) {
  await button(page, 'Archive').click();
  await button(page, 'Confirm archive').click();
  await expect(page.getByText('Device archived.')).toBeVisible();
}

test('dispositivo en pantalla móvil, edición, consulta y archivo', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await device(page);
  await expect(page.getByRole('heading', { name: 'Laptop' })).toBeVisible();
  expect(await page.evaluate(() => globalThis.document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await button(page, 'Edit details').click();
  const model = unique();
  await page.getByLabel('Model').fill(model);
  await button(page, 'Save changes').click();
  await expect(page.getByText('Changes saved.')).toBeVisible();
  await page.reload();
  await button(page, 'View details').click();
  await expect(page.getByText('Model: ' + model)).toBeVisible();
  await archive(page);
  await button(page, 'Back to devices').click();
  await page.getByLabel('Status').selectOption('ARCHIVED');
  await button(page, 'View details').click();
  await expect(page.getByText('Model: ' + model)).toBeVisible();
  await expect(button(page, 'Edit details')).toHaveCount(0);
});

async function draft(page) {
  await device(page);
  await page.goto('/publications/new');
  await page.getByLabel('Active device').selectOption({ index: 1 });
  await page.getByLabel('Type', { exact: true }).selectOption('DONATION');
  await page.getByLabel('Title').fill('Laptop donation');
  await page.getByLabel('Description').fill('Working laptop with charger');
  const category = unique();
  await page.getByLabel('Category').fill(category);
  await page.getByLabel('Location').fill('Quito');
  await button(page, 'Save draft').click();
  await expect(link(page, 'Edit draft')).toBeVisible();
  return category;
}

async function transition(page, action, status) {
  await button(page, action).click();
  await button(page, 'Confirm').click();
  await expect(page.getByText(status, { exact: true })).toBeVisible();
}

test('edición, publicación, catálogo anónimo y retiro', async ({ page, browser }) => {
  const category = await draft(page);
  const title = unique();
  await link(page, 'Edit draft').click();
  await page.getByLabel('Title').fill(title);
  await button(page, 'Save changes').click();
  await expect(page.getByRole('heading', { name: title })).toBeVisible();
  await transition(page, 'Publish', 'Published');
  const guest = await browser.newPage();
  try {
    await guest.goto('/publications');
    await guest.getByLabel('Category').fill(category);
    await button(guest, 'Apply filters').click();
    await link(guest, title).click();
    await expect(guest.getByRole('heading', { name: title })).toBeVisible();
    await transition(page, 'Retire', 'Closed');
    await guest.reload();
    await expect(guest.getByRole('alert')).toBeVisible();
    await expect(guest.getByText(title)).toHaveCount(0);
  } finally {
    await guest.close();
  }
});

test('un tercero no puede consultar ni editar el borrador privado', async ({ page, browser }) => {
  await draft(page);
  const other = await browser.newPage();
  try {
    await register(other);
    const id = page.url().split('/').pop();
    const denied = other.waitForResponse(r => r.url().endsWith('/publications/' + id) && r.request().method() === 'GET');
    await other.goto(page.url() + '/edit');
    expect((await denied).status()).toBe(404);
    await expect(other.getByRole('alert')).toBeVisible();
    await expect(button(other, 'Save changes')).toHaveCount(0);
  } finally {
    await other.close();
  }
});

test('Kafka cancela la publicación al archivar el dispositivo', async ({ page }) => {
  await draft(page);
  await transition(page, 'Publish', 'Published');
  const url = page.url();
  await page.goto('/devices');
  await button(page, 'View details').click();
  await archive(page);
  await expect(async () => {
    await page.goto(url);
    await expect(page.getByText('Cancelled', { exact: true })).toBeVisible({ timeout: 2000 });
  }).toPass({ timeout: 30000, intervals: [500, 1000, 2000] });
});
