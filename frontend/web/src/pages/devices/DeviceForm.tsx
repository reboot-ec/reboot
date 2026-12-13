import { useState } from 'react';
import type { FormEvent } from 'react';
import type { Device, DeviceCondition, DeviceInput, deviceService } from '@reboot/api-client';
import { Button } from '../../components/atoms/Button';
import { FormField } from '../../components/molecules/FormField';
import { SelectField } from '../../components/molecules/SelectField';
import { fieldError } from '../../components/molecules/ErrorBanner';
import { DeviceError } from './DeviceError';

export const conditions: Record<DeviceCondition, string> = {
  UNKNOWN: 'Unknown', WORKING: 'Working', PARTIALLY_WORKING: 'Partially working', DAMAGED: 'Damaged',
};

export const conditionOptions = Object.entries(conditions).map(([key, label]) =>
  <option key={key} value={key}>{label}</option>);

const titles = { create: 'Register device', edit: 'Edit details', condition: 'Update condition', archive: 'Confirm archive' };
export type Action = keyof typeof titles;

export function DeviceForm({ service, organizationId, device, action, cancel, saved }: {
  service: ReturnType<typeof deviceService>;
  organizationId?: string;
  device?: Device;
  action: Action;
  cancel: () => void;
  saved: (value: Device) => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [warning, setWarning] = useState('');
  const [condition, setCondition] = useState<DeviceCondition>(device?.condition ?? 'UNKNOWN');

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    const form = new FormData(event.currentTarget);
    const read = (key: string) => String(form.get(key) ?? '').trim();
    setError(undefined);
    setWarning('');
    setBusy(true);
    try {
      if (device && action === 'archive') return saved(await service.archive(device.id));
      if (device && action === 'condition') return saved(await service.condition(device.id, condition));

      const deviceType = read('deviceType');
      if (!deviceType) return setWarning('Enter a device type.');
      const changes: Partial<DeviceInput> = {};
      if (deviceType !== device?.deviceType) changes.deviceType = deviceType;
      for (const key of ['brand', 'model', 'description'] as const) {
        const value = read(key);
        if (value === (device?.[key] ?? '')) continue;
        if (!value) return setWarning('Existing values can be replaced but cannot be cleared.');
        changes[key] = value;
      }
      if (read('serialNumber')) changes.serialNumber = read('serialNumber');
      if (!device) return saved(await service.create({ ...changes, deviceType, condition }, organizationId));
      if (!Object.keys(changes).length) return setWarning('Change at least one field before saving.');
      saved(await service.update(device.id, changes));
    } catch (reason) {
      setError(reason);
    } finally {
      setBusy(false);
    }
  }

  return <form className="card management-form" onSubmit={submit}>
    <h2>{titles[action]}</h2>
    <fieldset disabled={busy}>
      {action === 'archive' && <p>Archive this {device?.deviceType}? Its history will remain available, but you will no longer be able to edit it.</p>}
      {(action === 'create' || action === 'edit') && <>
        <FormField label="Device type (required)" name="deviceType" required maxLength={60}
          defaultValue={device?.deviceType} error={fieldError(error, 'deviceType')} />
        <FormField label="Brand" name="brand" maxLength={100} defaultValue={device?.brand ?? ''} error={fieldError(error, 'brand')} />
        <FormField label="Model" name="model" maxLength={100} defaultValue={device?.model ?? ''} error={fieldError(error, 'model')} />
        <div>
          <FormField label="Serial number" name="serialNumber" maxLength={128} autoComplete="off"
            aria-describedby="serial-help" error={fieldError(error, 'serialNumber')} />
          <small id="serial-help">Private. Never displayed after saving. {device && 'Leave blank to keep the current number.'}</small>
        </div>
        <label className="field device-description">Description
          <textarea name="description" rows={4} maxLength={2000} defaultValue={device?.description ?? ''} />
          <small className="field-error">{fieldError(error, 'description')}</small>
        </label>
      </>}
      {(action === 'create' || action === 'condition') &&
        <SelectField label="Condition" value={condition} error={fieldError(error, 'condition')}
          onChange={event => setCondition(event.target.value as DeviceCondition)}>{conditionOptions}</SelectField>}
    </fieldset>
    {warning && <p className="field-error" role="alert">{warning}</p>}
    <DeviceError error={error} />
    <div className="badges">
      <Button type="submit" disabled={busy || (action === 'condition' && condition === device?.condition)}>
        {busy ? 'Saving…' : action === 'edit' ? 'Save changes' : titles[action]}
      </Button>
      <Button className="quiet-button" disabled={busy} onClick={cancel}>Cancel</Button>
    </div>
  </form>;
}
