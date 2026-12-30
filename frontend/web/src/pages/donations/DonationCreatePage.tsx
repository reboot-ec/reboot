import { useState } from 'react';
import * as React from 'react';
import { useNavigate } from 'react-router-dom';
import { useDonations } from '../../context/useDonations';
import { Button } from '../../components/atoms/Button';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';

export function DonationCreatePage() {
  const navigate = useNavigate();
  const donations = useDonations();
  const [publicationId, setPublicationId] = useState('');
  const [purpose, setPurpose] = useState('');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>();
  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (!publicationId.trim() || purpose.trim().length < 3) {
      setError(new Error('Enter a publication and a purpose of at least 3 characters.'));
      return;
    }
    setPending(true); setError(undefined);
    try { await donations.create({ publicationId: publicationId.trim(), purpose: purpose.trim() }, crypto.randomUUID()); navigate('/donations'); }
    catch (failure) { setError(failure); }
    finally { setPending(false); }
  }
  return <section className="container dashboard"><h1>Request donation</h1>{Boolean(error) && <ErrorBanner error={error} />}<form className="card" onSubmit={submit}><label>Publication ID<input required value={publicationId} onChange={event => setPublicationId(event.target.value)} /></label><label>Purpose<textarea required minLength={3} maxLength={1000} value={purpose} onChange={event => setPurpose(event.target.value)} /></label><div className="badges"><Button type="submit" disabled={pending}>{pending ? 'Submitting…' : 'Submit request'}</Button><Button type="button" className="quiet-button" onClick={() => navigate('/donations')}>Cancel</Button></div></form></section>;
}
