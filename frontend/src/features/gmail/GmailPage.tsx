import { GmailConnectionPanel } from './GmailConnectionPanel'

/**
 * «Correo» page (Day 17 phase 3, decision 5): the Gmail panel has its own page, so it stays
 * reachable when the dashboard metrics fail. The Google OAuth callback returns here
 * (`/correo?gmail=…`). Day 18 adds its content below the panel.
 */
export function GmailPage() {
  return (
    <section className="space-y-7">
      <div>
        <p className="text-sm font-semibold uppercase tracking-wide text-indigo-700">Gmail</p>
        <h1 className="mt-2 text-3xl font-bold text-slate-950">Correo</h1>
        <p className="mt-2 text-slate-600">Conexión con tu cuenta de Google y sincronización de los metadatos de tus correos.</p>
      </div>
      <GmailConnectionPanel />
    </section>
  )
}
