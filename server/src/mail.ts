import nodemailer from 'nodemailer';

export type Mail = (to: string, subject: string, text: string) => Promise<void>;

/** smtpUrl like smtps://user:pass@smtp.example.org:465 or smtp://user:pass@host:587 (STARTTLS). */
export function smtpMail(smtpUrl: string, from: string): Mail {
  const transport = nodemailer.createTransport(smtpUrl);
  return async (to, subject, text) => { await transport.sendMail({ from, to, subject, text }); };
}
