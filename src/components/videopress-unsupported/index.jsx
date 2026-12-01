import clsx from 'clsx';
import { useBlockProps } from '@wordpress/block-editor';
import { parse } from '@wordpress/block-serialization-default-parser';
import { Button, SandBox, Spinner } from '@wordpress/components';
import { store as coreStore } from '@wordpress/core-data';
import { useDispatch, useSelect } from '@wordpress/data';
import { useMemo, useState } from '@wordpress/element';
import { __, _x, sprintf } from '@wordpress/i18n';
import { Icon, info } from '@wordpress/icons';
import './style.scss';

/**
 * Placeholder for a `videopress/video` block the editor doesn't allow.
 *
 * Shows a playable preview of the video and explains that its settings can't
 * be edited. The block keeps its original markup.
 *
 * @param {Object}  props            Block edit props.
 * @param {Object}  props.attributes `core/missing` attributes, including the
 *                                   block's original markup.
 * @param {boolean} props.isSelected Whether the block is selected.
 *
 * @return {Element} The placeholder.
 */
export default function VideoPressUnsupported( { attributes, isSelected } ) {
	const blockProps = useBlockProps( {
		className: 'gutenberg-kit-videopress-unsupported',
	} );

	// Like core embeds, an overlay takes the first tap so it selects the block;
	// later taps reach the player until the block is deselected.
	const [ isInteractive, setIsInteractive ] = useState( false );
	if ( ! isSelected && isInteractive ) {
		setIsInteractive( false );
	}

	const guid = useMemo(
		() => getGuid( attributes.originalContent ),
		[ attributes.originalContent ]
	);
	const url = guid ? `https://videopress.com/v/${ guid }` : undefined;

	// Core-data fetches `/oembed/1.0/proxy` and caches the result, so moving
	// the block or remounting it doesn't fetch again. A failed fetch is `false`
	// and stays cached until invalidated, so failures offer a retry.
	const { preview, isLoading } = useSelect(
		( select ) => {
			if ( ! url ) {
				return { preview: false, isLoading: false };
			}
			const { getEmbedPreview, isResolving } = select( coreStore );
			const result = getEmbedPreview( url );
			return {
				preview: result,
				isLoading:
					result === undefined ||
					isResolving( 'getEmbedPreview', [ url ] ),
			};
		},
		[ url ]
	);
	const { invalidateResolution } = useDispatch( coreStore );

	// Plain elements rather than `figure`/`figcaption`, so theme styles for
	// those elements don't restyle this editor UI.
	return (
		<div { ...blockProps }>
			{ hasPlayer( preview ) ? (
				// Like core embeds, size the preview by the video's aspect ratio
				// rather than its content height, which can exceed the player.
				<div
					className="gutenberg-kit-videopress-unsupported__preview"
					style={ { aspectRatio: getAspectRatio( preview ) } }
				>
					<SandBox
						allowSameOrigin
						html={ preview.html }
						scripts={ preview.scripts }
						title={ sprintf(
							// translators: %s: host providing embed content e.g: www.youtube.com
							__( 'Embedded content from %s' ),
							'videopress.com'
						) }
						type="wp-has-aspect-ratio"
						onFocus={ () => setIsInteractive( true ) }
					/>
					{ ! isInteractive && (
						// Pointer-only, as in core embeds: keyboard users focus
						// the player directly, which also removes the overlay.
						// eslint-disable-next-line jsx-a11y/no-static-element-interactions
						<div
							className="gutenberg-kit-videopress-unsupported__overlay"
							onMouseUp={ () => setIsInteractive( true ) }
						/>
					) }
				</div>
			) : (
				<div
					className={ clsx(
						'gutenberg-kit-videopress-unsupported__placeholder',
						{ 'is-error': ! isLoading }
					) }
				>
					{ isLoading ? (
						<Spinner />
					) : (
						<>
							{ /* Core embed strings, so existing translations apply. */ }
							<div className="gutenberg-kit-videopress-unsupported__message">
								{ __(
									'Sorry, this content could not be embedded.'
								) }
							</div>
							{ url && (
								<Button
									__next40pxDefaultSize
									variant="secondary"
									onClick={ () =>
										invalidateResolution(
											'getEmbedPreview',
											[ url ]
										)
									}
								>
									{ _x( 'Try again', 'button label' ) }
								</Button>
							) }
						</>
					) }
				</div>
			) }
			<div className="gutenberg-kit-videopress-unsupported__notice">
				<Icon icon={ info } size={ 20 } />
				<span>
					{ __(
						'Editing VideoPress settings is not yet supported in the app. To make changes, edit the post on the web.',
						'gutenberg-kit'
					) }
				</span>
			</div>
		</div>
	);
}

/**
 * Reads the VideoPress guid from the block's original markup.
 *
 * @param {string} [originalContent] The block's original markup.
 *
 * @return {string|undefined} The guid, if valid.
 */
function getGuid( originalContent ) {
	const [ block ] = parse( originalContent ?? '' );
	const guid = block?.attrs?.guid;

	// Guids are alphanumeric; anything else would alter the embed URL.
	return typeof guid === 'string' && /^[a-z0-9]+$/i.test( guid )
		? guid
		: undefined;
}

/**
 * Whether an oEmbed preview contains the VideoPress player, which is always an
 * iframe. Some proxies answer an unknown video with the bare URL, not an error.
 *
 * @param {Object|false|undefined} preview oEmbed response.
 *
 * @return {boolean} Whether the preview can be shown.
 */
function hasPlayer( preview ) {
	return /<iframe[\s>]/i.test( preview?.html ?? '' );
}

/**
 * Returns the CSS aspect ratio of an oEmbed preview.
 *
 * @param {Object} preview        oEmbed response.
 * @param {number} preview.width  Embed width.
 * @param {number} preview.height Embed height.
 *
 * @return {string} The aspect ratio, 16:9 when the size is unknown.
 */
function getAspectRatio( { width, height } ) {
	return width > 0 && height > 0 ? `${ width } / ${ height }` : '16 / 9';
}
