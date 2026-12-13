import { Link } from 'react-router-dom';
import './landing.css';

const recoveryOptions = [
  { title: 'Repair', symbol: '↻', description: 'Find a technician who can help get your device working again.' },
  { title: 'Donate', symbol: '↗', description: 'Pass on useful electronics to people and organizations that can use them.' },
  { title: 'Recycle', symbol: '♻', description: 'Connect with a recycling center when a device has reached the end of its useful life.' },
];

export function LandingPage() {
  return <div className="reboot-landing">
    <header className="landing-header landing-width">
      <Link className="landing-brand" to="/" aria-label="REBOOT home">
        <span aria-hidden="true">↻</span>REBOOT
      </Link>
      <nav aria-label="Main navigation">
        <button className="landing-nav-link" type="button"
          onClick={() => document.getElementById('recovery-options')?.scrollIntoView()}>
          Recovery options
        </button>
        <Link className="landing-button landing-button-outline" to="/login">Sign in</Link>
      </nav>
    </header>

    <main className="landing-width">
      <section className="landing-hero">
        <div className="landing-intro">
          <h1>Give your devices a <em>second life.</em></h1>
          <p>REBOOT connects people and organizations with technicians, recipients, and recycling centers to keep electronics in use longer.</p>
          <Link className="landing-button landing-button-primary" to="/login">Get started <span aria-hidden="true">↗</span></Link>
          <Link className="landing-button landing-button-outline" to="/publications">Explore publications</Link>
        </div>
        <div className="landing-art" aria-hidden="true">
          <div className="landing-orbit landing-orbit-outer" />
          <div className="landing-orbit landing-orbit-inner" />
          <div className="landing-device">
            <div className="landing-device-screen"><span>↻</span></div>
          </div>
          <span className="landing-art-dot landing-art-dot-first" />
          <span className="landing-art-dot landing-art-dot-second" />
        </div>
      </section>

      <section className="landing-recovery" id="recovery-options" aria-labelledby="recovery-heading">
        <h2 id="recovery-heading">What can you do with your device?</h2>
        <div className="landing-options">
          {recoveryOptions.map(option => <article key={option.title}>
            <span className="landing-option-icon" aria-hidden="true">{option.symbol}</span>
            <h3>{option.title}</h3>
            <p>{option.description}</p>
          </article>)}
        </div>
      </section>
    </main>

    <footer className="landing-footer landing-width">
      <Link className="landing-brand" to="/" aria-label="REBOOT home">REBOOT</Link>
      <Link to="/login">Access your account <span aria-hidden="true">↗</span></Link>
    </footer>
  </div>;
}
