import { useEffect, useRef } from '@wordpress/element';
import { useRegistry, useSelect } from '@wordpress/data';
import { store as coreStore } from '@wordpress/core-data';
import { store as editorStore } from '@wordpress/editor';
import { onPostChanged } from '../../utils/bridge';
import { reportsPostActivity } from '../../utils/post-activity';

/**
 * How long the edits have to stay unchanged before the host hears of them, so
 * that typing sends one report rather than one per keystroke.
 */
const REPORT_DELAY_MS = 300;

/**
 * Tells the host whenever the edits change, with the whole post as the editor
 * has it: the persisted record with the unsaved edits over it. Saving changes
 * the edits too, as it clears them.
 *
 * Stand-in for the editor protocol's change reports. Only runs when the host
 * set `reportsPostActivity`. Edits made while the editor sets up, such as a
 * new post's template, aren't reported.
 */
export function useSyncPostChanges() {
	const registry = useRegistry();
	const editsReference = useSelect(
		( select ) => select( coreStore ).getReferenceByDistinctEdits(),
		[]
	);
	const initialReference = useRef( editsReference );

	useEffect( () => {
		if (
			! reportsPostActivity() ||
			editsReference === initialReference.current
		) {
			return;
		}

		const timer = setTimeout( () => {
			const {
				getCurrentPostId,
				getCurrentPostType,
				getEditedPostContent,
			} = registry.select( editorStore );
			const { getRawEntityRecord, getEntityRecordNonTransientEdits } =
				registry.select( coreStore );
			const type = getCurrentPostType();
			const id = getCurrentPostId();
			onPostChanged( {
				...getRawEntityRecord( 'postType', type, id ),
				...getEntityRecordNonTransientEdits( 'postType', type, id ),
				content: getEditedPostContent(),
			} );
		}, REPORT_DELAY_MS );
		return () => clearTimeout( timer );
	}, [ editsReference, registry ] );
}
