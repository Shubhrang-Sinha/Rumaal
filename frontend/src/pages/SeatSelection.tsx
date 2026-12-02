import React, { useState, useEffect, useRef } from 'react';
import { isAxiosError } from 'axios';
import { useParams, useNavigate, useLocation } from 'react-router-dom';
import Navbar from '../components/Navbar';
import { Armchair, ChevronLeft, CreditCard, Info, AlertCircle, CheckCircle2, Loader2, X, ShieldCheck } from 'lucide-react';
import { ShowAPI, SeatAPI, BookingAPI, getSeatWebSocketUrl } from '../services/api';
import { useAuth } from '../context/AuthContext';

interface SeatItem {
  id: number;
  seatNumber: string;
  row: string;
  col: number;
  seatType: string; // REGULAR, PREMIUM, VIP
}

interface ShowItem {
  ticketPrice: number;
  movie: { title: string };
  screen: { id: number; name: string; theater: { name: string } };
  showDate: string;
  startTime: string;
}

interface ProblemDetails {
  detail?: string;
  message?: string;
}

class SeatHoldUpdateError extends Error {
  readonly status: number;

  constructor(status: number, detail: string) {
    super(detail);
    this.status = status;
  }
}

const MAX_SEATS_PER_USER = 10;

const sameSeatIds = (a: SeatItem[], b: SeatItem[]): boolean => {
  if (a.length !== b.length) return false;
  const idsA = new Set(a.map(s => s.id));
  return b.every(s => idsA.has(s.id));
};

const SeatSelection: React.FC = () => {
  const { showId } = useParams<{ showId: string }>();
  const { user } = useAuth();
  return <SeatSelectionPage key={`${showId}:${user?.userId}`} showId={showId} />;
};

const SeatSelectionPage: React.FC<{ showId?: string }> = ({ showId }) => {
  const navigate = useNavigate();
  const location = useLocation();
  const { user, isAuthenticated } = useAuth();

  const [show, setShow] = useState<ShowItem | null>(null);
  const [allSeats, setAllSeats] = useState<SeatItem[]>([]);
  const [availableSeatIds, setAvailableSeatIds] = useState<Set<number>>(new Set());
  const [selectedSeats, setSelectedSeats] = useState<SeatItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [updatingSeats, setUpdatingSeats] = useState(false);
  const [error, setError] = useState('');
  const [seatNotice, setSeatNotice] = useState('');

  // Payment Modal & Idempotency State
  const [isPaymentOpen, setIsPaymentOpen] = useState(false);
  const [paymentMethod, setPaymentMethod] = useState<'upi' | 'card' | 'netbanking'>('upi');
  const [processingPayment, setProcessingPayment] = useState(false);
  const [paymentError, setPaymentError] = useState('');
  const idempotencyKeyRef = useRef<string | null>(null);
  const updatingSeatsRef = useRef(false);
  const allSeatsRef = useRef<SeatItem[]>([]);
  const selectedSeatsRef = useRef<SeatItem[]>([]);
  const isAuthenticatedRef = useRef(isAuthenticated);
  const seatPageRef = useRef<AbortController | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const wsAuthenticatedRef = useRef(false);
  const pendingHoldRequestsRef = useRef<Map<string, {
    resolve: () => void;
    reject: (reason: unknown) => void;
    timer: number;
  }>>(new Map());

  useEffect(() => {
    allSeatsRef.current = allSeats;
  }, [allSeats]);

  useEffect(() => {
    selectedSeatsRef.current = selectedSeats;
  }, [selectedSeats]);

  useEffect(() => {
    isAuthenticatedRef.current = isAuthenticated;
  }, [isAuthenticated]);

  useEffect(() => {
    idempotencyKeyRef.current = null;
  }, [selectedSeats, isPaymentOpen]);

  useEffect(() => {
    window.scrollTo(0, 0);
    if (!showId) return;

    const page = new AbortController();
    seatPageRef.current = page;
    let latestAvailability: { available: Set<number>; held: Set<number> } | null = null;
    let reconnectTimer: number | null = null;

    const rejectAllPending = (reason: Error) => {
      pendingHoldRequestsRef.current.forEach(pending => {
        window.clearTimeout(pending.timer);
        pending.reject(reason);
      });
      pendingHoldRequestsRef.current.clear();
    };

    const connectWebSocket = () => {
      if (page.signal.aborted) return;
      try {
        const ws = new WebSocket(getSeatWebSocketUrl(Number(showId)));
        wsRef.current = ws;
        wsAuthenticatedRef.current = false;

        ws.onopen = () => {
          if (page.signal.aborted || wsRef.current !== ws) return;
          const token = localStorage.getItem('bms_token');
          if (isAuthenticatedRef.current && token) {
            ws.send(JSON.stringify({ type: 'AUTH', token }));
          }
        };

        ws.onmessage = (event) => {
          if (page.signal.aborted || wsRef.current !== ws) return;
          try {
            const msg = JSON.parse(event.data);
            if (msg.type === 'AUTHENTICATED') {
              wsAuthenticatedRef.current = true;
            } else if (msg.type === 'SEAT_AVAILABILITY') {
              const newAvailSet = new Set<number>(msg.availableSeatIds || []);
              if (isAuthenticatedRef.current && !wsAuthenticatedRef.current) return;
              const myHeld = new Set<number>(msg.myHeldSeatIds || []);
              latestAvailability = { available: newAvailSet, held: myHeld };
              setAvailableSeatIds(newAvailSet);

              if (updatingSeatsRef.current || allSeatsRef.current.length === 0) {
                return;
              }

              if (isAuthenticatedRef.current) {
                const synced = allSeatsRef.current.filter(s => myHeld.has(s.id) && newAvailSet.has(s.id));
                if (!sameSeatIds(selectedSeatsRef.current, synced)) {
                  if (selectedSeatsRef.current.some(seat => !myHeld.has(seat.id))) {
                    setIsPaymentOpen(false);
                    setSeatNotice('Your temporary seat hold expired or was released. Select seats to continue.');
                  }
                  setSelectedSeats(synced);
                }
              } else {
                const kept = selectedSeatsRef.current.filter(s => newAvailSet.has(s.id));
                if (!sameSeatIds(selectedSeatsRef.current, kept)) {
                  setSelectedSeats(kept);
                  setSeatNotice('Some selected seats are no longer available.');
                }
              }
            } else if (msg.type === 'HOLDS_UPDATED' && msg.requestId) {
              const pending = pendingHoldRequestsRef.current.get(msg.requestId);
              if (pending) {
                pendingHoldRequestsRef.current.delete(msg.requestId);
                window.clearTimeout(pending.timer);
                pending.resolve();
              }
            } else if (msg.type === 'ERROR' && !msg.requestId && msg.status === 401) {
              wsAuthenticatedRef.current = false;
              setSeatNotice('Your login session has expired. Please sign in again to hold seats.');
            } else if (msg.type === 'ERROR' && msg.requestId) {
              const pending = pendingHoldRequestsRef.current.get(msg.requestId);
              if (pending) {
                pendingHoldRequestsRef.current.delete(msg.requestId);
                window.clearTimeout(pending.timer);
                pending.reject(new SeatHoldUpdateError(msg.status, msg.detail));
              }
            }
          } catch {
            // ignore malformed frames
          }
        };

        ws.onclose = () => {
          if (page.signal.aborted || wsRef.current !== ws) return;
          wsRef.current = null;
          wsAuthenticatedRef.current = false;
          rejectAllPending(new Error('WebSocket connection closed'));
          reconnectTimer = window.setTimeout(connectWebSocket, 2000);
        };

        ws.onerror = () => {
          ws.close();
        };
      } catch {
        if (!page.signal.aborted) {
          reconnectTimer = window.setTimeout(connectWebSocket, 2000);
        }
      }
    };

    const fetchShowAndSeats = async () => {
      try {
        setLoading(true);
        const showData = await ShowAPI.getById(Number(showId));
        if (page.signal.aborted) return;
        setShow(showData);

        const [seatsData, availableData] = await Promise.all([
          SeatAPI.getByScreen(showData.screen.id),
          SeatAPI.getAvailableByShow(Number(showId))
        ]);
        if (page.signal.aborted) return;

        allSeatsRef.current = seatsData;
        setAllSeats(seatsData);
        const available = latestAvailability?.available ?? new Set<number>(availableData.map((seat: SeatItem) => seat.id));
        setAvailableSeatIds(available);

        if (isAuthenticatedRef.current && latestAvailability) {
          const held = latestAvailability.held;
          setSelectedSeats(seatsData.filter((seat: SeatItem) => held.has(seat.id) && available.has(seat.id)));
        }
      } catch (err) {
        if (!page.signal.aborted) {
          console.error('Failed to load show seats:', err);
          setError('Could not load seats for this show. Please try again.');
        }
      } finally {
        if (!page.signal.aborted) {
          setLoading(false);
        }
      }
    };

    fetchShowAndSeats();
    queueMicrotask(connectWebSocket);

    return () => {
      page.abort();
      if (reconnectTimer !== null) {
        window.clearTimeout(reconnectTimer);
      }
      rejectAllPending(new Error('Component unmounted'));
      if (wsRef.current) {
        wsRef.current.close();
        wsRef.current = null;
      }
    };
  }, [showId, user?.userId]);

  const syncSeatHolds = async (seatIds: number[]) => {
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN && wsAuthenticatedRef.current) {
      const requestId = crypto.randomUUID();
      return new Promise<void>((resolve, reject) => {
        const timer = window.setTimeout(() => {
          pendingHoldRequestsRef.current.delete(requestId);
          reject(new Error('WebSocket hold update timed out'));
        }, 5000);
        pendingHoldRequestsRef.current.set(requestId, { resolve, reject, timer });
        try {
          ws.send(JSON.stringify({ type: 'UPDATE_HOLDS', requestId, seatIds }));
        } catch (err) {
          window.clearTimeout(timer);
          pendingHoldRequestsRef.current.delete(requestId);
          reject(err);
        }
      });
    }
    return BookingAPI.updateSeatHolds(Number(showId), seatIds);
  };

  const toggleSeat = async (seat: SeatItem) => {
    if (updatingSeatsRef.current) return;
    setSeatNotice('');
    const isDeselecting = selectedSeats.some(s => s.id === seat.id);
    const nextSeats = isDeselecting
      ? selectedSeats.filter(s => s.id !== seat.id)
      : [...selectedSeats, seat];

    if (!isDeselecting && nextSeats.length > MAX_SEATS_PER_USER) {
      setSeatNotice(`You can select up to ${MAX_SEATS_PER_USER} seats per user.`);
      return;
    }

    const currentUserId = user?.userId;
    if (isAuthenticated && currentUserId && showId) {
      if (!localStorage.getItem('bms_token')) {
        setSeatNotice('Your login session has expired. Please sign in again to hold seats.');
        setTimeout(() => {
          navigate('/login', { state: { from: location } });
        }, 1500);
        return;
      }
      const page = seatPageRef.current;
      try {
        updatingSeatsRef.current = true;
        setUpdatingSeats(true);
        await syncSeatHolds(nextSeats.map(s => s.id));
        if (!page?.signal.aborted) setSelectedSeats(nextSeats);
      } catch (err) {
        if (page?.signal.aborted) return;
        const response = isAxiosError<ProblemDetails>(err) ? err.response : undefined;
        const status = err instanceof SeatHoldUpdateError ? err.status : response?.status;
        const detail = err instanceof SeatHoldUpdateError ? err.message : response?.data?.detail;
        if (status === 401 || status === 403) {
          setSeatNotice('Your login session has expired. Please sign in again to hold seats.');
          setTimeout(() => {
            navigate('/login', { state: { from: location } });
          }, 1500);
        } else {
          setSeatNotice(detail || 'Could not hold this seat. Please refresh availability and try again.');
          if (status === 409 && !wsAuthenticatedRef.current) {
            try {
              const availableData: SeatItem[] = await SeatAPI.getAvailableByShow(Number(showId));
              if (page?.signal.aborted) return;
              const newAvailSet = new Set(availableData.map(availableSeat => availableSeat.id));
              setAvailableSeatIds(newAvailSet);
              setSelectedSeats(prev => prev.filter(s => newAvailSet.has(s.id)));
            } catch {
              setSeatNotice('That seat is no longer available, and availability could not be refreshed.');
            }
          }
        }
      } finally {
        if (!page?.signal.aborted) {
          updatingSeatsRef.current = false;
          setUpdatingSeats(false);
        }
      }
      return;
    }

    setSelectedSeats(nextSeats);
  };

  const getSeatPrice = (seatType: string) => {
    const base = show?.ticketPrice ?? 0;
    if (seatType === 'VIP') return base + 100;
    if (seatType === 'PREMIUM') return base + 50;
    return base;
  };

  const totalPrice = selectedSeats.reduce((sum, seat) => sum + getSeatPrice(seat.seatType), 0);

  const handleProceedToPay = () => {
    if (!isAuthenticated || !localStorage.getItem('bms_token')) {
      navigate('/login', { state: { from: location } });
      return;
    }
    setPaymentError('');
    setIsPaymentOpen(true);
  };

  const handleConfirmPayment = async () => {
    const currentUserId = user?.userId;
    if (!currentUserId || !localStorage.getItem('bms_token')) {
      setPaymentError('Your session has expired. Please sign in to confirm your booking.');
      setTimeout(() => {
        navigate('/login', { state: { from: location } });
      }, 1500);
      return;
    }

    try {
      setProcessingPayment(true);
      setPaymentError('');

      // Reuse or generate idempotency key for this booking attempt
      if (!idempotencyKeyRef.current) {
        idempotencyKeyRef.current = crypto.randomUUID();
      }

      const idempotencyKey = idempotencyKeyRef.current;

      // Simulate payment processing delay (1.2 seconds)
      await new Promise(res => setTimeout(res, 1200));

      // Create Booking with retained Idempotency Key
      const booking = await BookingAPI.create({
        userId: Number(currentUserId),
        showId: Number(showId),
        seatIds: selectedSeats.map(s => s.id),
        idempotencyKey
      });

      // Clear key on success
      idempotencyKeyRef.current = null;

      // Redirect to confirmation ticket page
      navigate(`/booking-confirmation/${booking.id}`);
    } catch (err) {
      console.error('Booking failed:', err);
      const response = isAxiosError<ProblemDetails>(err) ? err.response : undefined;
      const status = response?.status;
      let detail = response?.data?.detail;

      if (status === 401 || status === 403) {
        detail = 'Your login session has expired. Please sign in again to complete your booking.';
        setTimeout(() => {
          navigate('/login', { state: { from: location } });
        }, 2000);
      } else if (status === 409) {
        detail ||= 'These seats were just booked by another user. Please choose other seats.';
      } else if (!detail) {
        detail = response?.data?.message || (err instanceof Error ? err.message : undefined)
          || 'Payment or booking could not be completed. Please try again.';
      }

      setPaymentError(detail);
      if (status === 409) {
        try {
          const availableData: SeatItem[] = await SeatAPI.getAvailableByShow(Number(showId));
          const newAvailSet = new Set(availableData.map(s => s.id));
          setAvailableSeatIds(newAvailSet);

          const dropped = selectedSeats.filter(s => !newAvailSet.has(s.id));
          let remaining = selectedSeats.filter(s => newAvailSet.has(s.id));
          if (dropped.length) {
            if (remaining.length > 0) {
              try {
                await BookingAPI.updateSeatHolds(Number(showId), remaining.map(s => s.id));
              } catch {
                remaining = [];
              }
            }
            setSelectedSeats(remaining);
            setIsPaymentOpen(false);
            setSeatNotice(`Seats ${dropped.map(s => s.seatNumber).join(', ')} were just booked. Choose another seat to continue.`);
          } else {
            setSelectedSeats([]);
            setIsPaymentOpen(false);
            setSeatNotice(detail || 'Your seat hold expired. Please reselect your seats to continue.');
          }
        } catch {
          setPaymentError('Could not refresh seat availability. Please try again.');
        }
      }
    } finally {
      setProcessingPayment(false);
    }
  };

  if (loading) {
    return (
      <div style={{ background: 'var(--bg-dark)', height: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
        <div style={{ width: '40px', height: '40px', border: '4px solid var(--primary-muted)', borderTopColor: 'var(--primary)', borderRadius: '50%', animation: 'spin 1s linear infinite' }}></div>
      </div>
    );
  }

  if (error || !show) {
    return (
      <main style={{ background: 'var(--bg-dark)', minHeight: '100vh', padding: '8rem 2rem', color: 'white', textAlign: 'center' }}>
        <Navbar />
        <AlertCircle size={48} style={{ color: '#f87171', margin: '0 auto 1.5rem' }} />
        <h2>{error || 'Show not found'}</h2>
        <button onClick={() => navigate(-1)} className="btn-primary" style={{ marginTop: '2rem' }}>Go Back</button>
      </main>
    );
  }

  // Group seats by row
  const rowsMap = new Map<string, SeatItem[]>();
  allSeats.forEach(seat => {
    if (!rowsMap.has(seat.row)) {
      rowsMap.set(seat.row, []);
    }
    rowsMap.get(seat.row)!.push(seat);
  });
  // Sort rows and columns
  const sortedRows = Array.from(rowsMap.keys()).sort();
  sortedRows.forEach(r => {
    rowsMap.get(r)!.sort((a, b) => a.col - b.col);
  });

  return (
    <main style={{ background: 'var(--bg-dark)', minHeight: '100vh', paddingBottom: '10rem', color: 'white' }}>
      <Navbar />
      
      <div className="container" style={{ paddingTop: '7rem' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '3rem', flexWrap: 'wrap', gap: '1rem' }}>
          <button onClick={() => navigate(-1)} style={{ color: 'white', background: 'none', border: 'none', display: 'flex', alignItems: 'center', gap: '0.5rem', fontWeight: 500, cursor: 'pointer', opacity: 0.8 }}>
            <ChevronLeft size={20} /> Back
          </button>
          
          <div style={{ textAlign: 'center' }}>
            <h1 style={{ fontSize: '2.25rem', letterSpacing: '-1px', marginBottom: '0.25rem' }}>{show.movie?.title}</h1>
            <p style={{ color: 'var(--text-muted)', fontSize: '0.95rem' }}>
              {show.screen?.theater?.name} ({show.screen?.name}) • {show.showDate} at {show.startTime.slice(0, 5)}
            </p>
          </div>
          
          <div style={{ width: '80px' }}></div>
        </div>

        {/* Screen Indicator */}
        <div style={{ textAlign: 'center', marginBottom: '5rem' }}>
          <div style={{
            width: '80%',
            height: '8px',
            background: 'linear-gradient(to right, transparent, var(--primary), transparent)',
            boxShadow: '0 15px 30px rgba(225, 29, 72, 0.5)',
            margin: '0 auto 1.5rem',
            borderRadius: '100%'
          }}></div>
          <span style={{ color: 'var(--text-muted)', fontSize: '0.8rem', letterSpacing: '4px', fontWeight: 600 }}>SCREEN THIS WAY</span>
        </div>

        {seatNotice && <p role="alert" style={{ color: '#fca5a5', marginBottom: '1rem' }}>{seatNotice}</p>}

        {/* Dynamic Seat Grid */}
        <div style={{ 
          display: 'flex', 
          flexDirection: 'column', 
          gap: '1rem', 
          alignItems: 'center',
          padding: '2.5rem 1.5rem',
          background: 'rgba(255, 255, 255, 0.02)',
          borderRadius: '32px',
          border: '1px solid var(--glass-border)',
          overflowX: 'auto'
        }}>
          {sortedRows.map(row => (
            <div key={row} style={{ display: 'flex', gap: '1rem', alignItems: 'center' }}>
              <span style={{ width: '2rem', color: 'var(--text-muted)', fontWeight: 700, fontSize: '0.9rem', textAlign: 'center' }}>{row}</span>
              <div style={{ display: 'flex', gap: '0.65rem' }}>
                {rowsMap.get(row)!.map(seat => {
                  const isAvailable = availableSeatIds.has(seat.id);
                  const isSelected = selectedSeats.some(s => s.id === seat.id);
                  const isOccupied = !isAvailable;

                  return (
                    <button
                      key={seat.id}
                      disabled={isOccupied || updatingSeats}
                      onClick={() => toggleSeat(seat)}
                      title={`${seat.seatNumber} (${seat.seatType}) - ₹${getSeatPrice(seat.seatType)}`}
                      style={{
                        width: '38px',
                        height: '38px',
                        borderRadius: '10px',
                        background: isOccupied ? '#1e293b' : isSelected ? 'var(--primary)' : 'rgba(255, 255, 255, 0.03)',
                        border: isOccupied ? 'none' : isSelected ? '1px solid var(--primary)' : '1px solid var(--glass-border)',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        transition: 'var(--transition)',
                        cursor: isOccupied || updatingSeats ? 'not-allowed' : 'pointer',
                        transform: isSelected ? 'scale(1.1)' : 'scale(1)',
                        position: 'relative'
                      }}
                      className={!isOccupied ? "hover-seat" : ""}
                    >
                      <Armchair size={18} color={isOccupied ? '#475569' : (isSelected ? 'white' : 'var(--text-muted)')} />
                    </button>
                  );
                })}
              </div>
            </div>
          ))}
        </div>

        {/* Legend */}
        <div style={{ display: 'flex', justifyContent: 'center', gap: '2.5rem', marginTop: '3.5rem', flexWrap: 'wrap' }}>
          {[
            { label: 'Available', color: 'transparent', border: '1px solid var(--glass-border)' },
            { label: 'Selected', color: 'var(--primary)', border: 'none' },
            { label: 'Unavailable', color: '#1e293b', border: 'none' },
          ].map((item, i) => (
            <div key={i} style={{ display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
              <div style={{ width: '20px', height: '20px', borderRadius: '6px', background: item.color, border: item.border }}></div>
              <span style={{ fontSize: '0.9rem', fontWeight: 500, color: 'var(--text-muted)' }}>{item.label}</span>
            </div>
          ))}
        </div>

        <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', gap: '0.5rem', marginTop: '2rem', color: 'rgba(255,255,255,0.4)', fontSize: '0.85rem' }}>
          <Info size={14} />
          <span>Select up to 10 seats. Signed-in selections are held live in memory until booking (5-minute timeout).</span>
        </div>
      </div>

      {/* Floating Summary Bar */}
      {selectedSeats.length > 0 && (
        <div className="glass-effect animate-fade" style={{
          position: 'fixed',
          bottom: '2.5rem',
          left: '50%',
          transform: 'translateX(-50%)',
          width: 'min(90%, 800px)',
          padding: '1.25rem 2.5rem',
          borderRadius: '24px',
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          boxShadow: 'var(--shadow-premium)',
          zIndex: 1001,
          border: '1px solid rgba(225, 29, 72, 0.3)',
          background: 'rgba(15, 23, 42, 0.95)',
          backdropFilter: 'blur(16px)'
        }}>
          <div style={{ display: 'flex', gap: '2rem', alignItems: 'center' }}>
            <div>
              <div style={{ fontSize: '0.85rem', color: 'var(--text-muted)', marginBottom: '0.25rem' }}>
                {selectedSeats.length} Seat{selectedSeats.length > 1 ? 's' : ''} Selected
              </div>
              <div style={{ maxHeight: '40px', overflowX: 'auto', display: 'flex', gap: '0.5rem', color: 'white', fontWeight: 600 }}>
                {selectedSeats.map(s => s.seatNumber).join(', ')}
              </div>
            </div>
            <div style={{ height: '40px', width: '1px', background: 'var(--glass-border)' }}></div>
            <div>
              <div style={{ fontSize: '0.85rem', color: 'var(--text-muted)', marginBottom: '0.25rem' }}>Total Amount</div>
              <div style={{ fontSize: '1.75rem', fontWeight: 800, color: 'var(--primary)' }}>₹{totalPrice}</div>
            </div>
          </div>
          
          <button 
            onClick={handleProceedToPay}
            disabled={updatingSeats}
            className="btn-primary" 
            style={{ padding: '0.9rem 2.5rem', fontSize: '1.1rem', borderRadius: '16px', cursor: updatingSeats ? 'not-allowed' : 'pointer' }}
          >
            Proceed to Pay
            <CreditCard size={20} />
          </button>
        </div>
      )}

      {/* Payment Gateway Modal */}
      {isPaymentOpen && (
        <div style={{
          position: 'fixed',
          inset: 0,
          background: 'rgba(0, 0, 0, 0.75)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 2000,
          padding: '1rem'
        }}>
          <div className="glass-effect animate-fade" style={{
            width: '100%',
            maxWidth: '480px',
            background: '#0f172a',
            border: '1px solid var(--glass-border)',
            borderRadius: '28px',
            padding: '2.5rem',
            position: 'relative',
            boxShadow: 'var(--shadow-premium)'
          }}>
            <button 
              onClick={() => setIsPaymentOpen(false)}
              disabled={processingPayment}
              style={{
                position: 'absolute',
                top: '1.5rem',
                right: '1.5rem',
                background: 'none',
                border: 'none',
                color: 'var(--text-muted)',
                cursor: 'pointer'
              }}
            >
              <X size={20} />
            </button>

            <div style={{ textAlign: 'center', marginBottom: '2rem' }}>
              <div style={{ 
                width: '50px', 
                height: '50px', 
                borderRadius: '16px', 
                background: 'rgba(225, 29, 72, 0.1)', 
                color: 'var(--primary)',
                display: 'flex', 
                alignItems: 'center', 
                justifyContent: 'center',
                margin: '0 auto 1rem'
              }}>
                <ShieldCheck size={28} />
              </div>
              <h2 style={{ fontSize: '1.75rem', marginBottom: '0.25rem' }}>Secure Checkout</h2>
              <p style={{ color: 'var(--text-muted)', fontSize: '0.9rem' }}>Paying ₹{totalPrice} for {selectedSeats.length} ticket(s)</p>
            </div>

            {paymentError && (
              <div style={{
                background: 'rgba(239, 68, 68, 0.1)',
                border: '1px solid rgba(239, 68, 68, 0.3)',
                borderRadius: '14px',
                padding: '0.75rem 1rem',
                color: '#f87171',
                fontSize: '0.85rem',
                marginBottom: '1.5rem',
                display: 'flex',
                alignItems: 'center',
                gap: '0.5rem'
              }}>
                <AlertCircle size={16} />
                <span>{paymentError}</span>
              </div>
            )}

            {/* Payment Method Switcher */}
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: '0.5rem', marginBottom: '1.75rem' }}>
              {(['upi', 'card', 'netbanking'] as const).map(method => (
                <button
                  key={method}
                  onClick={() => setPaymentMethod(method)}
                  style={{
                    padding: '0.6rem 0.5rem',
                    borderRadius: '12px',
                    background: paymentMethod === method ? 'var(--primary)' : 'rgba(255, 255, 255, 0.04)',
                    border: paymentMethod === method ? 'none' : '1px solid var(--glass-border)',
                    color: 'white',
                    fontWeight: 600,
                    fontSize: '0.85rem',
                    cursor: 'pointer',
                    textTransform: 'uppercase'
                  }}
                >
                  {method === 'upi' ? '⚡ UPI' : method === 'card' ? '💳 Card' : '🏛️ NetBanking'}
                </button>
              ))}
            </div>

            {/* Simulated Payment Notice */}
            <div style={{
              background: 'rgba(255, 255, 255, 0.03)',
              border: '1px solid var(--glass-border)',
              borderRadius: '16px',
              padding: '1.25rem',
              marginBottom: '2rem'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', marginBottom: '0.5rem', color: '#38bdf8', fontWeight: 600, fontSize: '0.9rem' }}>
                <ShieldCheck size={18} />
                Demonstration Gateway (Test Mode)
              </div>
              <p style={{ color: 'var(--text-muted)', fontSize: '0.85rem', lineHeight: 1.5, margin: 0 }}>
                This is a simulation environment. No real funds, card numbers, or UPI credentials are required or processed.
                Click below to finalize your ticket booking under simulated <strong>{paymentMethod.toUpperCase()}</strong> payment.
              </p>
            </div>

            <button
              onClick={handleConfirmPayment}
              disabled={processingPayment}
              className="btn-primary"
              style={{
                width: '100%',
                padding: '1rem',
                fontSize: '1.05rem',
                borderRadius: '16px',
                justifyContent: 'center',
                cursor: 'pointer'
              }}
            >
              {processingPayment ? (
                <>
                  <Loader2 size={18} className="animate-spin" />
                  Processing Payment & Reserving Seats...
                </>
              ) : (
                <>
                  <CheckCircle2 size={18} />
                  Pay ₹{totalPrice} & Confirm
                </>
              )}
            </button>
          </div>
        </div>
      )}
      
      <style>{`
        .hover-seat:hover {
          border-color: var(--primary) !important;
          background: rgba(225, 29, 72, 0.2) !important;
          transform: scale(1.15) translateY(-2px);
        }
      `}</style>
    </main>
  );
};

export default SeatSelection;
