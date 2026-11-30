// Build settings come from the environment (a committed .env.* file, or the Dockerfile build args); none has a fallback.
const required = (value: string | undefined, name: string): string => {
  if (!value) throw new Error(`Missing build setting ${name}`)
  return value
}

export const API = required(import.meta.env.VITE_API_URL, 'VITE_API_URL')
export const IDP = required(import.meta.env.VITE_IDP_URL, 'VITE_IDP_URL')
