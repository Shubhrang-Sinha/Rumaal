import React, { createContext, useContext, useState, useEffect } from 'react';
import api from '../services/api';

export interface UserProfile {
  userId: number;
  email: string;
  name?: string;
  role: string;
  token: string;
}
