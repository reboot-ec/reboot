import { Navigate } from 'react-router-dom';
import { DashboardActionCard } from '../components/molecules/DashboardActionCard';
import { CitizenImpactSummary } from '../components/organisms/CitizenImpactSummary';
import { CitizenWelcome } from '../components/organisms/CitizenWelcome';
import { useAuth } from '../context/AuthContext';

export function CitizenDashboardPage() {
  const { user, profileType } = useAuth();
  if (!user) return null;
  if (!profileType) return <p role="alert">Your account requires review. Contact support to verify your account type.</p>;
  if (profileType === 'ORG_REPRESENTATIVE') return <Navigate replace to="/organizations/mine" />;

  return (
    <>
      <CitizenWelcome fullName={user.fullName} />
      <section className="card-grid" aria-label="Device recovery options">
        <DashboardActionCard title="Donate a Device"
          description="Give working electronics to students, NGOs, and communities"
          to="/organizations?type=NGO&type=INSTITUTION" />
        <DashboardActionCard title="Find a Repair Shop"
          description="Extend your device lifespan with help from repair technicians"
          to="/organizations?type=REPAIR_SHOP" />
        <DashboardActionCard title="Recycle E-Waste"
          description="Find recycling centers that accept broken electronics"
          to="/organizations?type=RECYCLING_CENTER" />
      </section>
      <CitizenImpactSummary />
    </>
  );
}
