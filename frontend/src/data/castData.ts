export interface CastMember {
  name: string;
  role: string;
  img: string;
  department?: 'Acting' | 'Directing';
}

// Generates an avatar with initials if photo fails to load or lacks verified URL
