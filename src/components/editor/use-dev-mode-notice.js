import { useEffect, useRef } from '@wordpress/element';
import { useDispatch } from '@wordpress/data';
import { store as noticesStore } from '@wordpress/notices';
import { isDevMode } from '../../utils/dev-mode';
import { getGBKit } from '../../utils/bridge';

export function useDevModeNotice() {
	const noticeShownRef = useRef( false );
	const { createWarningNotice } = useDispatch( noticesStore );

	useEffect( () => {
		const hasDevMode = isDevMode();
		const hasNativeBridge = !! getGBKit().post;

		if ( hasDevMode && ! noticeShownRef.current ) {
			noticeShownRef.current = true;
			// Left untranslated: only developers see development mode.
			const message = hasNativeBridge
				? 'Editor loaded in development mode.'
				: 'Editor loaded in development mode without a native bridge.';
			createWarningNotice( message, {
				type: 'snackbar',
				isDismissible: true,
			} );
		}
	}, [ createWarningNotice ] );
}
