export type ImageVariant = '250x0' | '650x0' | '250x0-edges' | '650x0-edges';

export function imageUrl(fileName: string, variant?: ImageVariant): string {
	return variant ? `/image/${variant}/${fileName}` : `/image/${fileName}`;
}

export function imageSrcset(fileName: string, { edges = false } = {}): string {
	const suffix = edges ? '-edges' : '';
	return [250, 650]
		.map((w) => {
			const variant = `${w}x0${suffix}` as ImageVariant;
			return `${imageUrl(fileName, variant)} ${w}w`;
		})
		.join(', ');
}
